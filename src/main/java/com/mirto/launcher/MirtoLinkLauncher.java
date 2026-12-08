package com.mirto.launcher;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import javafx.application.Application;
import javafx.application.Platform;
import javafx.animation.Interpolator;
import javafx.animation.ScaleTransition;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeItem;
import javafx.scene.image.Image;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.text.Text;
import javafx.stage.Stage;
import javafx.util.Duration;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Application entry point and shell composition.
 *
 * <p>The window is assembled from three extracted components: {@link RailView}
 * (left rail + connection tree), {@link ConnectionForm} (detail form) and
 * {@link ConnectionActions} (connection CRUD/import/export). This class keeps the
 * lifecycle, the launch orchestration, the readiness strip and the dialogs.
 */
public class MirtoLinkLauncher extends Application {
    private static final boolean DEVELOP = false;
    // Keep in sync with the <version> in pom.xml; when running from a packaged
    // jar the manifest value wins (see resolveVersion()).
    // Package-private so UpdateChecker can use it as the single source of truth
    // for the running version when the jar manifest carries no Implementation-Version.
    static final String FALLBACK_VERSION = "1.9.7";
    private static final String VERSION = DEVELOP ? "Development " + FALLBACK_VERSION : resolveVersion();

    /**
     * Reads the implementation version from the jar manifest when available so
     * the title never drifts from the build version; falls back to the constant.
     */
    private static String resolveVersion() {
        try {
            String v = MirtoLinkLauncher.class.getPackage().getImplementationVersion();
            if (v != null && !v.trim().isEmpty()) {
                return v;
            }
        } catch (Exception ignored) {
            // fall through to constant
        }
        return FALLBACK_VERSION;
    }

    private static final Logger LOG = LoggerFactory.getLogger(MirtoLinkLauncher.class);
    private Image LAUNCHER_ICON;
    private Image BRIDGELINK_ICON;

    private final ObservableList<Connection> connectionsList = FXCollections.observableArrayList();

    // Extracted UI components + connection controller.
    private RailView rail;
    private ConnectionForm form;
    private ConnectionActions actions;

    // Action bar (launch controls, readiness strip, update notice).
    private Button launchButton;
    private Button cancelButton;
    private ProgressBar progressBar;
    private ProgressIndicator progressIndicator;
    private Text progressText;
    private HBox statusRow;
    private HBox updateNotice;
    private Label updateStatusLabel;
    private Button openReleaseButton;
    private Button dismissUpdateButton;
    private String lastReleaseUrl;
    private String lastDownloadUrl; // asset matching this OS/arch, when the release has one

    // Shared tunnel lifecycle (launch flow + "Test" button) and the launch sequence.
    private final TunnelManager tunnelManager = new TunnelManager();
    private final LaunchOrchestrator launchOrchestrator = new LaunchOrchestrator(tunnelManager);
    private volatile boolean isLaunching = false;
    private Stage primaryStage;
    private final String[] startupArgs; // raw application arguments (data dir override)
    private String appDir;     // Application directory
    private File dataFolder;   // "data" folder within appDir
    private File cacheFolder;  // New "cache" folder within appDir
    private ConnectionStore connectionStore; // Persistence layer (load/save/import/export)
    private ConnectionHealth connectionHealth; // background reachability probes
    private UpdateChecker updateChecker;       // new-release notification

    // "Time Out" shell state.
    private BorderPane shellRoot;
    // Readiness-strip state labels (ADDRESS is the only hard gate; the rest —
    // including the tunnel, by design — are informational and never block launch).
    private Label addressCheckState;
    private Label credentialCheckState;
    private Label runtimeCheckState;
    private Label tunnelCheckState;
    private boolean tunnelTestedOk = false;
    private boolean launchWasReady = false;
    private Boolean sshAvailableCache; // PATH scan is done once per session

    /** No-arg constructor required by the JavaFX launcher (see {@link #main}). */
    public MirtoLinkLauncher() {
        this(null);
    }

    /**
     * @param args raw application arguments; when present, the first one overrides
     *             the application directory (same behaviour as before). Needed as
     *             an explicit field because {@code getParameters()} is not usable
     *             from the static shutdown hook registered in {@link #main}.
     */
    public MirtoLinkLauncher(String[] args) {
        this.startupArgs = args != null ? args : new String[0];
    }

    @Override
    public void start(Stage stage) {
        primaryStage = stage;
        getAppHolder()[0] = this; // allow the shutdown hook to clean up the SSH tunnel
        LAUNCHER_ICON = new Image("/images/logo.png");
        BRIDGELINK_ICON = new Image("/images/BridgeLink.png");
        stage.setTitle("Mirto-Launcher (" + VERSION + ")");

        try {
            stage.getIcons().add(LAUNCHER_ICON);
        } catch (Exception e) {
            // Handle icon loading failure
        }

        initializeDirectories();
        connectionStore = new ConnectionStore(dataFolder, new File(appDir));

        // Background reachability probes: status dots in the connection tree
        connectionHealth = new ConnectionHealth();
        connectionHealth.setListener((conn, status, message) -> {
            if (rail != null) {
                // Re-render the cells only: rebuilding the tree here would drop
                // the user's selection on every background probe.
                rail.getTree().refresh();
            }
        });
        connectionHealth.startMonitoring(new java.util.HashSet<>());
        // Probe connections as they are loaded/added (initial load included)
        connectionsList.addListener((javafx.collections.ListChangeListener<Connection>) change -> {
            while (change.next()) {
                if (change.wasAdded()) {
                    for (Connection c : change.getAddedSubList()) {
                        connectionHealth.check(c);
                    }
                }
            }
        });

        connectionsList.addAll(loadConnections());

        /* ---------- Shell: rail (left) + detail (right) + action bar (bottom) ---------- */
        BorderPane root = new BorderPane();
        shellRoot = root;

        rail = new RailView(LAUNCHER_ICON, VERSION, connectionsList, connectionHealth, dataFolder,
                () -> isLaunching, new RailView.Listener() {
            @Override
            public void onNew() {
                actions.createNewConnection();
            }

            @Override
            public void onImport() {
                actions.importConnections();
            }

            @Override
            public void onExport() {
                actions.exportConnections();
            }

            @Override
            public void onRefreshStatus() {
                if (connectionHealth != null) {
                    connectionHealth.checkAllNow();
                }
            }

            @Override
            public void onCollectLogs() {
                collectDiagnostics();
            }

            @Override
            public void onThemeToggled(boolean dark) {
                applyTheme(dark);
            }

            @Override
            public void onLaunchSelected() {
                launch();
            }

            @Override
            public void onRenameCommitted(Connection conn) {
                actions.handleRename(conn);
            }
        });

        form = new ConnectionForm(LAUNCHER_ICON, BRIDGELINK_ICON, dataFolder, new ConnectionForm.Listener() {
            @Override
            public void onFormChanged() {
                actions.updateSaveButtonState();
            }

            @Override
            public void onTunnelTextChanged() {
                tunnelTestedOk = false; // a changed command is untested again
            }

            @Override
            public void onNew() {
                actions.createNewConnection();
            }

            @Override
            public void onSave() {
                actions.saveCurrentConnection();
            }

            @Override
            public void onRevert() {
                actions.revertChanges();
            }

            @Override
            public void onDuplicate() {
                actions.duplicateConnection();
            }

            @Override
            public void onDelete() {
                actions.deleteCurrentConnection();
            }

            @Override
            public void onTestTunnel() {
                testSshTunnel();
            }

            @Override
            public void onPickIcon() {
                actions.pickIcon();
            }
        });

        actions = new ConnectionActions(stage, LAUNCHER_ICON, BRIDGELINK_ICON, connectionsList, connectionStore,
                connectionHealth, form, rail, () -> isLaunching, this::refreshActionStates,
                this::showAlert, dataFolder);

        // Selection model: form + profile buttons follow the tree selection.
        rail.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, newVal) -> {
            Connection selectedConn = newVal != null ? newVal.getValue() : null;
            Connection oldConn = oldVal != null ? oldVal.getValue() : null;
            boolean connectionChanged = selectedConn != oldConn;
            actions.handleSelectionChanged(selectedConn, connectionChanged);
        });

        // Detail pane (right): the extracted connection form.
        ScrollPane detailScroll = new ScrollPane(form.getRoot());
        detailScroll.getStyleClass().add("detail-scroll");
        detailScroll.setFitToWidth(true);
        detailScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);

        /* ---------- Action bar (bottom): Time Out strip + launch ---------- */
        progressBar = new ProgressBar(0.0);
        progressBar.setMaxWidth(Double.MAX_VALUE);
        progressIndicator = new ProgressIndicator(-1.0);
        progressIndicator.setPrefHeight(20.0);
        progressText = new Text("Requesting main JNLP...");

        // Launch status row (progress bar + spinner + message), shown while launching.
        statusRow = new HBox(10, progressBar, progressIndicator, progressText);
        statusRow.getStyleClass().add("status-row");
        HBox.setHgrow(progressBar, Priority.ALWAYS);

        launchButton = new Button("Launch");
        launchButton.getStyleClass().add("btn-primary");
        launchButton.setOnAction(e -> launch());
        cancelButton = new Button("Cancel");
        cancelButton.setOnAction(e -> cancelLaunch());
        cancelButton.setVisible(false);
        StackPane buttonStack = new StackPane(launchButton, cancelButton);
        buttonStack.setAlignment(Pos.CENTER_RIGHT);

        // Time Out readiness strip. ADDRESS is the only hard gate; CREDENTIALS,
        // RUNTIME and TUNNEL are informational — the tunnel never blocks launch.
        HBox readinessStrip = new HBox(16);
        readinessStrip.getStyleClass().add("readiness-strip");
        addressCheckState = makeCheckItem(readinessStrip, "ADDRESS");
        credentialCheckState = makeCheckItem(readinessStrip, "CREDENTIALS");
        runtimeCheckState = makeCheckItem(readinessStrip, "RUNTIME");
        tunnelCheckState = makeCheckItem(readinessStrip, "TUNNEL");

        CheckBox closeWindowCheckBox = form.getCloseWindowCheckBox();

        // Update notice strip (hidden until a newer release is found).
        updateStatusLabel = new Label("");
        updateStatusLabel.getStyleClass().add("update-notice-label");
        openReleaseButton = new Button("Download");
        openReleaseButton.setOnAction(e -> {
            String target = lastDownloadUrl != null ? lastDownloadUrl : lastReleaseUrl;
            if (target != null) {
                getHostServices().showDocument(target);
            }
        });
        dismissUpdateButton = new Button("\u00D7");
        dismissUpdateButton.setOnAction(e -> setUpdateNoticeVisible(false));
        updateNotice = new HBox(8);
        updateNotice.getStyleClass().add("update-notice");
        updateNotice.getChildren().addAll(updateStatusLabel, openReleaseButton, dismissUpdateButton);
        updateNotice.setVisible(false);
        updateNotice.setManaged(false);

        Region actionSpacer = new Region();
        HBox.setHgrow(actionSpacer, Priority.ALWAYS);
        HBox mainRow = new HBox(16, readinessStrip, actionSpacer, closeWindowCheckBox, buttonStack);
        mainRow.setAlignment(Pos.CENTER_LEFT);

        VBox actionbar = new VBox(8);
        actionbar.getStyleClass().add("actionbar");
        actionbar.getChildren().addAll(updateNotice, statusRow, mainRow);
        setProgressControlsVisible(false);

        // Assemble shell: rail | detail / action bar.
        root.setLeft(rail.getRoot());
        root.setCenter(detailScroll);
        root.setBottom(actionbar);

        // Select first connection
        if (!connectionsList.isEmpty()) {
            TreeItem<Connection> firstGroup = rail.getGroupItems().get(0);
            if (firstGroup != null && !firstGroup.getChildren().isEmpty()) {
                rail.select(firstGroup.getChildren().get(0));
            }
        }

        Scene scene = new Scene(root, 980, 640);
        applyThemeToScene(scene); // stylesheet + current theme class on the root node
        stage.setScene(scene);
        stage.setOnCloseRequest(this::handleWindowCloseRequest);
        stage.show();

        stage.setMinWidth(860);
        stage.setMinHeight(560);

        // Capture the initial snapshot so the dirty-tracking (Save/Revert) works
        // from the very first selection made above.
        actions.takeSnapshot();
        form.getSaveButton().setDisable(true);
        form.getRevertButton().setDisable(true);

        // Initialize readiness strip + Launch availability for the current
        // (possibly empty) selection — otherwise they stay at their defaults.
        refreshActionStates();

        // Keyboard shortcuts. SHORTCUT maps to Cmd on macOS and Ctrl elsewhere,
        // so the same bindings feel native on all three platforms.
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.S, KeyCombination.SHORTCUT_DOWN),
                () -> { if (!isLaunching) actions.saveCurrentConnection(); });
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.N, KeyCombination.SHORTCUT_DOWN),
                () -> actions.createNewConnection());
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.DELETE, KeyCombination.SHORTCUT_DOWN),
                () -> actions.deleteCurrentConnection());
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.ENTER, KeyCombination.SHORTCUT_DOWN),
                () -> { if (!isLaunching) launch(); });

        rail.getNewButton().requestFocus();

        // Check write permissions to "data" and "cache" folders after showing the application
        checkWritePermissions(stage);

        // Check GitHub for a newer release (silent; shows a banner when found)
        updateChecker = new UpdateChecker();
        updateChecker.checkAsync(false, result -> {
            if (result.updateAvailable) {
                showUpdateBanner(result.latestVersion, result.releaseUrl, result.downloadUrl);
            }
        });
    }

    /** Shows the "new version available" notice strip in the action bar. */
    private void showUpdateBanner(String latestVersion, String releaseUrl, String downloadUrl) {
        lastReleaseUrl = releaseUrl;
        lastDownloadUrl = downloadUrl != null && !downloadUrl.isEmpty() ? downloadUrl : null;
        updateStatusLabel.setText("New version available: v" + latestVersion);
        openReleaseButton.setText(lastDownloadUrl != null ? "Download" : "Release page");
        setUpdateNoticeVisible(true);
    }

    /** Shows/hides the "new version" notice strip in the action bar. */
    private void setUpdateNoticeVisible(boolean visible) {
        if (updateNotice == null) return;
        updateNotice.setVisible(visible);
        updateNotice.setManaged(visible);
    }

    /* ================= "Time Out" shell helpers ================= */

    /** Adds one "LABEL + state" item to the readiness strip; returns the state label. */
    private Label makeCheckItem(HBox strip, String labelText) {
        HBox item = new HBox(5);
        item.getStyleClass().add("check-item");
        Label l = new Label(labelText);
        l.getStyleClass().add("check-label");
        Label state = new Label("");
        state.getStyleClass().add("check-state-info");
        item.getChildren().addAll(l, state);
        strip.getChildren().add(item);
        return state;
    }

    private enum CheckKind { CLEARED, FLAGGED, INFO }

    /** Sets a readiness-strip state label with its visual kind. */
    private void setCheckState(Label state, String text, CheckKind kind) {
        if (state == null) return;
        state.setText(text);
        state.getStyleClass().removeAll("check-state-cleared", "check-state-flagged", "check-state-info");
        switch (kind) {
            case CLEARED:  state.getStyleClass().add("check-state-cleared"); break;
            case FLAGGED:  state.getStyleClass().add("check-state-flagged"); break;
            default:       state.getStyleClass().add("check-state-info");    break;
        }
    }

    /** Refreshes the Time Out readiness strip from the current form state. */
    private void updateReadinessStrip() {
        if (addressCheckState == null) return; // strip not built yet

        String address = form.getAddressField().getText().trim();
        setCheckState(addressCheckState, address.isEmpty() ? "missing" : "ready",
                address.isEmpty() ? CheckKind.FLAGGED : CheckKind.CLEARED);

        boolean credsSet = !form.getUsernameField().getText().trim().isEmpty()
                || (form.getPasswordField().getText() != null && !form.getPasswordField().getText().isEmpty());
        setCheckState(credentialCheckState, credsSet ? "set" : "not set", CheckKind.INFO);

        String runtime;
        if (form.getCustomJavaRadio().isSelected()) {
            runtime = form.getCustomJavaField().getText().trim().isEmpty() ? "custom — path missing" : "custom JDK";
        } else {
            BundledJava bj = form.getBundledJavaCombo().getValue();
            runtime = (bj != null ? bj.toString() : "bundled") + " · " + form.getHeapSizeCombo().getValue().toString();
        }
        setCheckState(runtimeCheckState, runtime, CheckKind.INFO);

        // Tunnel is informational only: its presence or absence never blocks launch.
        String tunnelCmd = form.getSshTunnelField().getText().trim();
        boolean sshMissing = !tunnelCmd.isEmpty() && !sshAvailable();
        form.setSshHelpVisible(sshMissing);
        if (tunnelCmd.isEmpty()) {
            setCheckState(tunnelCheckState, "none", CheckKind.INFO);
        } else if (sshMissing) {
            setCheckState(tunnelCheckState, "ssh not found", CheckKind.FLAGGED);
        } else if (tunnelTestedOk) {
            setCheckState(tunnelCheckState, "tested OK", CheckKind.CLEARED);
        } else {
            setCheckState(tunnelCheckState, "configured — not tested", CheckKind.INFO);
        }
    }

    /** True when the OpenSSH client is in PATH (probed once per session). */
    private boolean sshAvailable() {
        Boolean cached = sshAvailableCache;
        if (cached == null) {
            cached = SshSupport.isAvailable();
            sshAvailableCache = cached;
        }
        return cached;
    }

    /** Launch availability: a selected connection with a non-empty address. */
    private void updateLaunchState() {
        if (launchButton == null || isLaunching) return;
        Connection selected = rail.getSelectedConnection();
        boolean ready = selected != null && !form.getAddressField().getText().trim().isEmpty();
        if (ready && !launchWasReady) {
            igniteLaunchButton(); // the one authored moment: Launch ignites when cleared
        }
        launchWasReady = ready;
        launchButton.setDisable(!ready);
    }

    /** Subtle ignition pulse on the Launch button (ease-out, auto-reversing). */
    private void igniteLaunchButton() {
        ScaleTransition pulse = new ScaleTransition(Duration.millis(320), launchButton);
        pulse.setFromX(1.0);
        pulse.setFromY(1.0);
        pulse.setToX(1.04);
        pulse.setToY(1.04);
        pulse.setCycleCount(2);
        pulse.setAutoReverse(true);
        pulse.setInterpolator(Interpolator.EASE_OUT);
        pulse.play();
    }

    /** Refreshes readiness strip + Launch availability (call on any form change). */
    private void refreshActionStates() {
        updateReadinessStrip();
        updateLaunchState();
    }

    /* ================= Theme (light/dark) ================= */

    public static boolean isDarkTheme() {
        return ThemeManager.isDark();
    }

    public static void setDarkTheme(boolean dark) {
        ThemeManager.setDark(dark);
    }

    /** Applies the Mirto stylesheet + current theme to any scene (dialogs included). */
    public static void applyThemeToScene(Scene scene) {
        ThemeManager.applyToScene(scene);
    }

    /** Switches the main window theme live (persisted). */
    private void applyTheme(boolean dark) {
        ThemeManager.setDark(dark);
        ThemeManager.applyToRoot(shellRoot, dark);
    }

    private void initializeDirectories() {
        // Get the application directory (where the JAR or class file resides)
        try {
            String jarPath = MirtoLinkLauncher.class.getProtectionDomain().getCodeSource().getLocation().toURI().getPath();
            appDir = new File(jarPath).getParent(); // Parent directory of the JAR/class file
            appDir = URLDecoder.decode(appDir, StandardCharsets.UTF_8.name()); // Decode path
        } catch (Exception e) {
            appDir = System.getProperty("user.dir"); // Fallback to user.dir if detection fails
            LOG.warn("Failed to determine application directory: {}", e.getMessage());
        }

        if (startupArgs.length > 0 && StringUtils.isNotBlank(startupArgs[0])) {
            appDir = startupArgs[0]; // Override with first parameter if provided
        }

        File appRoot = new File(appDir);
        File baseDir = appRoot;
        // System install locations (/opt/... on Linux, /Applications on macOS,
        // Program Files on Windows) are usually not writable by regular users:
        // keep user data in the platform's per-user folder instead so settings
        // survive and can always be saved.
        if (!AppDirs.isWritableBase(appRoot)) {
            baseDir = AppDirs.dataHome();
            LOG.warn("Application folder is not writable ({}); storing data in {}", appDir, baseDir);
            AppDirs.migrateDataFolder(new File(appRoot, "data"), new File(baseDir, "data"));
            // Compatibility: pick up settings written by older builds in the home folder.
            for (File legacyBase : AppDirs.legacyDataHomes()) {
                if (!legacyBase.getAbsoluteFile().equals(baseDir.getAbsoluteFile())) {
                    AppDirs.migrateDataFolder(new File(legacyBase, "data"), new File(baseDir, "data"));
                }
            }
        }

        // Set up data and cache folders
        dataFolder = new File(baseDir, "data");
        cacheFolder = new File(baseDir, "cache");

        // Copy resource icons to data/icons folder
        copyResourceIconsToDataFolder();
    }

    private void checkWritePermissions(Stage stage) {
        // Check "data" folder
        StringBuilder errorMessage = new StringBuilder();

        if (!dataFolder.exists()) {
            try {
                dataFolder.mkdirs(); // Create the "data" folder if it doesn't exist
            } catch (SecurityException e) {
                errorMessage.append("Cannot create 'data' folder in: ").append(appDir)
                        .append("\nError: ").append(e.getMessage()).append("\n");
            }
        }

        if (dataFolder.exists() && !dataFolder.isDirectory()) {
            errorMessage.append("'data' path exists but is not a directory: ")
                    .append(dataFolder.getAbsolutePath()).append("\n");
        } else if (dataFolder.exists()) {
            try {
                File tempFile = File.createTempFile("test", ".tmp", dataFolder);
                tempFile.delete(); // Clean up
            } catch (IOException e) {
                errorMessage.append("No write permission in 'data' folder: ")
                        .append(dataFolder.getAbsolutePath())
                        .append("\nError: ").append(e.getMessage()).append("\n");
            }
        }

        // Check "cache" folder
        if (!cacheFolder.exists()) {
            try {
                cacheFolder.mkdirs(); // Create the "cache" folder if it doesn't exist
            } catch (SecurityException e) {
                errorMessage.append("Cannot create 'cache' folder in: ").append(appDir)
                        .append("\nError: ").append(e.getMessage()).append("\n");
            }
        }

        if (cacheFolder.exists() && !cacheFolder.isDirectory()) {
            errorMessage.append("'cache' path exists but is not a directory: ")
                    .append(cacheFolder.getAbsolutePath()).append("\n");
        } else if (cacheFolder.exists()) {
            try {
                File tempFile = File.createTempFile("test", ".tmp", cacheFolder);
                tempFile.delete(); // Clean up
            } catch (IOException e) {
                errorMessage.append("No write permission in 'cache' folder: ")
                        .append(cacheFolder.getAbsolutePath())
                        .append("\nError: ").append(e.getMessage()).append("\n");
            }
        }

        // Show alert if there are any errors
        if (errorMessage.length() > 0) {
            showWritePermissionAlert(stage, errorMessage.toString());
        }
    }

    private void showWritePermissionAlert(Stage stage, String message) {
        Alert alert = new Alert(Alert.AlertType.WARNING);
        alert.initOwner(stage);
        alert.setTitle("Write Permission Error");
        alert.setHeaderText("Cannot write to required folders");
        alert.setContentText(message + "\nSome features (e.g., saving connections or caching) may not work. " +
                "Please ensure the 'data' and 'cache' folders are writable.");
        alert.showAndWait();
    }

    private void launch() {
        if (isLaunching || form.getAddressField().getText().isEmpty()) return;

        isLaunching = true;
        setUIEnabled(false);
        setProgressControlsVisible(true);
        progressText.setText("Launching " + form.getAddressField().getText());
        progressBar.setProgress(0.0);
        progressIndicator.setProgress(-1.0);
        cancelButton.setDisable(false);

        // Snapshot the form state up front: the orchestrator runs on its own thread
        // and must not read live controls after launch has started.
        String customJavaHome = form.getCustomJavaRadio().isSelected() ? form.getCustomJavaField().getText() : null;
        JavaConfig javaConfig = new JavaConfig(form.getHeapSizeCombo().getValue().toString(),
                form.getBundledJavaCombo().getValue().toString(), form.getJvmOptionsField().getText(), customJavaHome);
        Credential credential = new Credential(StringUtils.trim(form.getUsernameField().getText()),
                StringUtils.trim(form.getPasswordField().getText()));

        // Icon path and connection name for the selected connection (UI concern).
        TreeItem<Connection> selectedItem = rail.getSelectedItem();
        String iconPath = null;
        String connectionName = null;
        if (selectedItem != null && selectedItem.getValue() != null && selectedItem.getValue().getAddress() != null) {
            Connection selectedConnection = selectedItem.getValue();
            connectionName = selectedConnection.getName();

            if (selectedConnection.getIcon() != null && !selectedConnection.getIcon().trim().isEmpty()) {
                String iconFileName = selectedConnection.getIcon();
                if (iconFileName.startsWith("resource:")) {
                    // Remove the "resource:" prefix and use the filename directly from data/icons
                    iconFileName = iconFileName.substring("resource:".length());
                }

                // All icons (resource and user-uploaded) are now in data/icons folder.
                // The name comes from the profile, so resolve it safely.
                File iconFile = IconNames.resolve(new File(dataFolder, "icons"), iconFileName);
                if (iconFile != null && iconFile.isFile()) {
                    iconPath = iconFile.getAbsolutePath();
                }
            }
        }

        LaunchOrchestrator.Request request = new LaunchOrchestrator.Request(
                form.getAddressField().getText(),
                form.getSshTunnelField().getText().trim(),
                !form.getUseSshTunnelCheckBox().isSelected(),
                cacheFolder,
                form.getClearCacheCheckBox().isSelected(),
                javaConfig,
                credential,
                form.getShowConsoleCheckBox().isSelected(),
                iconPath,
                connectionName,
                form.getTrustSelfSignedCheckBox().isSelected());

        launchOrchestrator.start(request, new LaunchOrchestrator.Listener() {
            @Override
            public void status(String message) {
                Platform.runLater(() -> progressText.setText(message));
            }

            @Override
            public void bar(double value) {
                Platform.runLater(() -> progressBar.setProgress(value));
            }

            @Override
            public void launched(Connection launchedConn) {
                Platform.runLater(() -> {
                    // Update the last-launched timestamp on the connection in our list
                    // and persist it so the "sort by last launched" feature works.
                    if (launchedConn != null && launchedConn.getName() != null && !launchedConn.getName().isEmpty()) {
                        for (Connection c : connectionsList) {
                            if (StringUtils.equals(c.getName(), launchedConn.getName())) {
                                c.setLastLaunchedMs(launchedConn.getLastLaunchedMs());
                                break;
                            }
                        }
                        actions.saveConnections(); // persist the timestamp
                    }
                    if (form.getCloseWindowCheckBox().isSelected()) {
                        primaryStage.close();
                    } else {
                        resetUI();
                    }
                });
            }

            @Override
            public void cancelled() {
                Platform.runLater(() -> {
                    progressText.setText("Launch cancelled");
                    resetUI();
                });
            }

            @Override
            public void failed(Throwable error) {
                Platform.runLater(() -> {
                    showErrorDialog(error, "Launch Failed");
                    resetUI();
                });
            }
        });
    }

    private void cancelLaunch() {
        if (!launchOrchestrator.isRunning()) return;
        Platform.runLater(() -> progressText.setText("Cancelling..."));
        launchOrchestrator.cancel();
    }

    /** Used by the shutdown hook in main(): terminates any tunnel that was started. */
    public void stopTunnels() {
        tunnelManager.stop();
    }

    /**
     * Validates the tunnel command currently typed in the form, then briefly
     * opens the tunnel to verify it works, and closes it again.
     */
    private void testSshTunnel() {
        String cmd = form.getSshTunnelField().getText().trim();
        if (cmd.isEmpty()) {
            Alert info = new Alert(Alert.AlertType.INFORMATION);
            info.setTitle("SSH Tunnel");
            info.setHeaderText("No SSH tunnel configured");
            info.setContentText("Enter a command like:\n  ssh -L 8443:mirth.prova.it:8443 root@node01.picopalla.it\nthen press Test again.");
            info.initOwner(primaryStage);
            info.showAndWait();
            return;
        }

        String error = SshTunnel.validate(cmd);
        if (error != null) {
            showAlert("Invalid SSH Tunnel command: " + error);
            return;
        }

        final SshTunnel tunnel = SshTunnel.parse(cmd);

        // Fail fast if the local end is already bound, so the user gets a clear
        // message instead of a confusing "timed out waiting for the tunnel".
        String portError = SshTunnel.checkLocalPortFree(tunnel.localHost, tunnel.localPort);
        if (portError != null) {
            showAlert(portError);
            return;
        }

        form.getSshTunnelTestButton().setDisable(true);
        Thread t = new Thread(() -> {
            String message;
            Alert.AlertType type;
            try {
                tunnelManager.start(tunnel);
                message = "Tunnel established successfully:\n" +
                        String.join(" ", tunnel.buildCommand()) + "\n\n" +
                        "localhost:" + tunnel.localPort + " is forwarding to " +
                        tunnel.remoteHost + ":" + tunnel.remotePort + ".\n" +
                        "The test tunnel has been closed; it will be reopened automatically at Launch.";
                type = Alert.AlertType.INFORMATION;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                message = "Tunnel test cancelled.";
                type = Alert.AlertType.WARNING;
            } catch (Exception e) {
                message = e.getMessage() != null ? e.getMessage() : e.toString();
                type = Alert.AlertType.ERROR;
            } finally {
                tunnelManager.stop();
            }
            final String resultMessage = message;
            final Alert.AlertType resultType = type;
            // The Alert (and its Stage) must be created on the FX Application Thread.
            Platform.runLater(() -> {
                Alert alert = new Alert(resultType);
                alert.setTitle("SSH Tunnel Test");
                alert.setHeaderText(resultType == Alert.AlertType.INFORMATION ? "OK" : "Failed");
                alert.setContentText(resultMessage);
                alert.initOwner(primaryStage);
                alert.showAndWait();
                form.getSshTunnelTestButton().setDisable(false);
                // Reflect the outcome in the readiness strip (informational only —
                // a failed test never blocks launch, it just stays unverified).
                tunnelTestedOk = (resultType == Alert.AlertType.INFORMATION);
                updateReadinessStrip();
            });
        }, "SSH Tunnel Test");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Zips the launcher log, the client logs, the JVM crash files and the JVM options
     * into one file, so the user can send us a single attachment after a crash.
     */
    private void collectDiagnostics() {
        List<File> folders = new ArrayList<>();
        File logFolder = ProcessLauncher.logsDirectory(AppDirs.dataHome());
        folders.add(dataFolder);
        folders.add(logFolder);
        File appLogFolder = new File(dataFolder, ProcessLauncher.LOGS_FOLDER);
        if (!appLogFolder.getAbsoluteFile().equals(logFolder.getAbsoluteFile())) {
            folders.add(appLogFolder);
        }
        folders.add(new File(System.getProperty("user.dir", ".")));
        if (appDir != null) {
            folders.add(new File(appDir));
        }

        List<Connection> snapshot = new ArrayList<>(connectionsList);
        String details = DiagnosticsBundle.describeEnvironment(VERSION, snapshot, folders);
        File target = dataFolder;

        Thread worker = new Thread(() -> {
            try {
                DiagnosticsBundle.Result result = DiagnosticsBundle.collect(target, folders, details);
                Platform.runLater(() -> showBundleDialog(result));
            } catch (Exception e) {
                LOG.error("Cannot build the diagnostics bundle", e);
                Platform.runLater(() -> showAlert("Cannot build the diagnostics bundle: " + e.getMessage()));
            }
        }, "diagnostics-bundle");
        worker.setDaemon(true);
        worker.start();
    }

    /** Tells where the bundle is and offers to open its folder. */
    private void showBundleDialog(DiagnosticsBundle.Result result) {
        StringBuilder text = new StringBuilder();
        text.append("Send this file to the support address:\n")
                .append(result.zip().getAbsolutePath()).append("\n\n")
                .append("Files in the bundle: ").append(result.included().size());
        if (!result.skipped().isEmpty()) {
            text.append("\n\nToo big to include (send separately):\n")
                    .append(String.join("\n", result.skipped()));
        }

        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        alert.setTitle("Collect logs");
        alert.setHeaderText("Diagnostics bundle ready");
        alert.setContentText(text.toString());
        alert.getDialogPane().setMinWidth(560.0);
        ButtonType openFolder = new ButtonType("Open folder", ButtonBar.ButtonData.OK_DONE);
        alert.getButtonTypes().setAll(openFolder, ButtonType.CLOSE);
        attachOwner(alert);
        Optional<ButtonType> choice = alert.showAndWait();
        if (choice.isPresent() && choice.get() == openFolder && result.zip().getParentFile() != null) {
            getHostServices().showDocument(result.zip().getParentFile().toURI().toString());
        }
    }

    private void setUIEnabled(boolean enabled) {
        Connection selected = rail.getSelectedConnection();
        boolean finalEnabled = enabled && selected != null;

        // Disable input fields and specific buttons based on selection
        form.setEditingEnabled(finalEnabled);

        // Other UI elements only disabled during launch
        boolean launchEnabled = enabled;
        form.getCloseWindowCheckBox().setDisable(!launchEnabled);
        rail.setControlsEnabled(launchEnabled);
        launchButton.setDisable(!finalEnabled);
    }

    private void resetUI() {
        progressBar.setProgress(0.0);
        progressIndicator.setProgress(-1.0);
        progressText.setText("");
        setUIEnabled(true);
        setProgressControlsVisible(false);
        isLaunching = false;

        // need update Save button after reset UI
        // Apply after launcher
        actions.updateSaveButtonState();
    }

    private void setProgressControlsVisible(boolean visible) {
        if (statusRow != null) {
            statusRow.setVisible(visible);
            statusRow.setManaged(visible);
        }
        launchButton.setVisible(!visible);
        cancelButton.setVisible(visible);
    }

    private List<Connection> loadConnections() {
        if (connectionStore == null) {
            return new ArrayList<>();
        }
        List<String> passwordWarnings = new ArrayList<>();
        try {
            List<Connection> connections = connectionStore.load(passwordWarnings);

            // Semantic validation: surface unusable entries (bad address/heap size)
            // now with a precise message instead of an opaque failure at launch.
            String problems = ConnectionsValidator.validate(connections);
            if (problems != null) {
                showStartupWarning("Some saved connections have invalid settings and may fail to launch:\n" + problems);
            }
            if (!passwordWarnings.isEmpty()) {
                showStartupWarning("Some saved passwords could not be decrypted and were cleared.\n"
                        + String.join("\n", passwordWarnings));
            }
            return connections;
        } catch (IOException e) {
            showStartupWarning("Unable to load connections from " + connectionStore.connectionsFile().getAbsolutePath()
                    + ". The file is corrupt or has an unexpected structure.\nError: " + e.getMessage());
            return new ArrayList<>();
        }
    }

    /**
     * Warns about unsaved edits before closing the launcher; consumes the close
     * request when the user chooses to stay.
     */
    private void handleWindowCloseRequest(javafx.stage.WindowEvent event) {
        if (!isLaunching && actions.isDirty()) {
            Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
            alert.setTitle("Unsaved Changes");
            alert.setHeaderText("There are unsaved changes for the selected connection.");
            alert.setContentText("Do you want to leave without saving?");
            Stage dialogStage = (Stage) alert.getDialogPane().getScene().getWindow();
            dialogStage.getIcons().add(LAUNCHER_ICON);
            alert.initOwner(primaryStage);
            Optional<ButtonType> response = alert.showAndWait();
            if (!response.isPresent() || response.get() != ButtonType.OK) {
                event.consume();
                return;
            }
        }
        tunnelManager.stop();
        if (connectionHealth != null) {
            connectionHealth.shutdown();
        }
    }

    public void showAlert(String err) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle("Error");
        // Multi-line, file-path-heavy messages belong in the content area: as a
        // header they get clipped and push the dialog wider than the screen.
        alert.setHeaderText("Operation failed");
        alert.setContentText(err != null ? err : "Unknown error");
        alert.getDialogPane().setMinWidth(420);
        attachOwner(alert);
        alert.showAndWait();
    }

    /**
     * Shows a warning that is only known during {@code start()} (e.g. while loading
     * saved connections). Deferred to the FX event queue so it runs after the main
     * window exists: the dialog then has an owner and does not block startup as an
     * orphaned modal shown before any stage is visible.
     */
    private void showStartupWarning(String message) {
        Platform.runLater(() -> {
            Alert alert = new Alert(Alert.AlertType.WARNING);
            alert.setTitle("Warning");
            alert.setHeaderText("Saved configuration needs attention");
            alert.setContentText(message);
            alert.getDialogPane().setMinWidth(480);
            attachOwner(alert);
            alert.showAndWait();
        });
    }

    /**
     * Sets the dialog owner only when the primary stage is ready (has a scene).
     * Alerts raised during {@code start()} run before {@code setScene}, and calling
     * {@code initOwner} on a scene-less stage throws an NPE in JavaFX.
     */
    private void attachOwner(Alert alert) {
        if (primaryStage != null && primaryStage.getScene() != null) {
            alert.initOwner(primaryStage);
        }
    }

    private void showErrorDialog(Throwable t, String header) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle("Error");
        alert.setHeaderText(header);
        alert.setResizable(true);
        alert.setHeight(550.0);
        alert.setWidth(550.0);
        TextArea textArea = new TextArea(ExceptionUtils.getStackTrace(t));
        textArea.setEditable(false);
        alert.getDialogPane().setContent(textArea);
        attachOwner(alert);
        alert.show();
    }

    /**
     * Copies all resource icons to the data/icons folder for easy access
     */
    private void copyResourceIconsToDataFolder() {
        try {
            // Create icons directory if it doesn't exist
            File iconsFolder = new File(dataFolder, "icons");
            if (!iconsFolder.exists()) {
                iconsFolder.mkdirs();
            }

            // List of default icon names from resources
            String[] defaultIconNames = {
                "deep-learning.png", "healthcare.png", "sharing.png",
                "sun.png", "support.png", "support2.png", "transfer.png"
            };

            // Copy icons from /icons/ folder
            for (String iconName : defaultIconNames) {
                try {
                    InputStream iconStream = getClass().getResourceAsStream("/icons/" + iconName);
                    if (iconStream != null) {
                        File targetFile = new File(iconsFolder, iconName);

                        // Only copy if file doesn't exist or if resource is newer
                        if (!targetFile.exists()) {
                            try (FileOutputStream fos = new FileOutputStream(targetFile)) {
                                byte[] buffer = new byte[1024];
                                int bytesRead;
                                while ((bytesRead = iconStream.read(buffer)) != -1) {
                                    fos.write(buffer, 0, bytesRead);
                                }
                            }
                            log("Copied resource icon: " + iconName + " to " + targetFile.getAbsolutePath());
                        }
                        iconStream.close();
                    }
                } catch (IOException e) {
                    log("Failed to copy resource icon " + iconName + ": " + e.getMessage());
                }
            }
        } catch (Exception e) {
            log("Error setting up resource icons: " + e.getMessage());
        }
    }

    /** Thin alias over SLF4J so existing call sites keep working unchanged. */
    private void log(String message) {
        LOG.debug(message);
    }

    public static void main(String[] args) {
        // SSL verification is per-connection via ConnectionHealth and DownloadJNLP.
        // The old global trust-all bypass was removed: it disabled verification for
        // ALL HTTPS connections regardless of the Trust self-signed checkbox. Each
        // HTTPS operation now uses the JVM default (proper verification) or a
        // per-connection trust-all factory when the user opts in.
        // Keep a reference to the running application so the shutdown hook can
        // terminate any SSH tunnel process spawned by the launcher (Java 8 API only).
        RUNTIME_APP_HOLDER = new MirtoLinkLauncher[1];
        final MirtoLinkLauncher[] appHolder = RUNTIME_APP_HOLDER;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            MirtoLinkLauncher app = appHolder[0];
            if (app != null) {
                try {
                    app.stopTunnels();
                } catch (Throwable t) {
                    // best-effort cleanup: never let the hook crash the JVM shutdown
                }
            }
        }, "ssh-tunnel-cleanup"));
        Application.launch(MirtoLinkLauncher.class, args);
    }

    /** Shared holder so {@link #start} and the shutdown hook in {@link #main} can meet. */
    private static MirtoLinkLauncher[] RUNTIME_APP_HOLDER;

    @SuppressWarnings("unchecked")
    private static MirtoLinkLauncher[] getAppHolder() {
        MirtoLinkLauncher[] holder = RUNTIME_APP_HOLDER;
        return holder != null ? holder : new MirtoLinkLauncher[1];
    }
}
