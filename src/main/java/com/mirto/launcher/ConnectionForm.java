package com.mirto.launcher;

import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.RadioButton;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * Detail pane of the "Time Out" shell: the connection form (SERVER / RUNTIME /
 * ACCESS &amp; LAUNCH), its toolbar and the empty state shown when no profile is
 * selected.
 *
 * <p>The form owns the controls and the field-to-model mapping; user intents are
 * forwarded to a {@link Listener} implemented by {@code ConnectionActions}.
 */
public class ConnectionForm {

    /** Callbacks towards the controller; the form never persists anything itself. */
    public interface Listener {
        /** Any form value changed: refresh dirty state, readiness strip and Launch. */
        void onFormChanged();
        /** The SSH tunnel command changed: a previous successful test is stale. */
        void onTunnelTextChanged();
        void onNew();
        void onSave();
        void onRevert();
        void onDuplicate();
        void onDelete();
        void onTestTunnel();
        void onPickIcon();
    }

    private final Listener listener;
    private final File dataFolder;
    private final Image bridgeLinkIcon;

    private final VBox detailForm;
    private final VBox emptyState;

    private final TextField groupField;
    private final TextField addressField;
    private final TextField usernameField;
    private final PasswordField passwordField;
    private final ComboBox<BundledJava> bundledJavaCombo;
    private final ComboBox<HeapMemory> heapSizeCombo;
    private final TextField jvmOptionsField;
    private final TextArea notesArea;
    private final RadioButton bundledJavaRadio;
    private final RadioButton customJavaRadio;
    private final TextField customJavaField;
    private final CheckBox showConsoleCheckBox;
    private final CheckBox clearCacheCheckBox;
    private final CheckBox trustSelfSignedCheckBox;
    private final CheckBox closeWindowCheckBox;
    private final TextField sshTunnelField;
    private final Button sshTunnelTestButton;
    private final CheckBox useSshTunnelCheckBox;
    private final Label sshTunnelHelp;
    private final Button iconButton;
    private final Button saveButton;
    private final Button revertButton;
    private final Button duplicateButton;
    private final Button deleteButton;

    /** Temporarily selected icon (before save). */
    private String tempSelectedIcon;

    public ConnectionForm(Image launcherIcon, Image bridgeLinkIcon, File dataFolder, Listener listener) {
        this.listener = listener;
        this.dataFolder = dataFolder;
        this.bridgeLinkIcon = bridgeLinkIcon;

        detailForm = new VBox(0);

        // Profile toolbar: per-connection actions.
        HBox profileToolbar = new HBox(8);
        profileToolbar.getStyleClass().add("profile-toolbar");
        saveButton = new Button("Save");
        saveButton.setOnAction(e -> listener.onSave());
        revertButton = new Button("Revert");
        revertButton.setDisable(true);
        revertButton.setTooltip(new Tooltip("Discard unsaved changes and restore the saved values"));
        revertButton.setOnAction(e -> listener.onRevert());
        duplicateButton = new Button("Duplicate");
        duplicateButton.setOnAction(e -> listener.onDuplicate());
        deleteButton = new Button("Delete");
        deleteButton.setDisable(true);
        deleteButton.getStyleClass().add("btn-danger");
        deleteButton.setOnAction(e -> listener.onDelete());
        Region toolbarSpacer = new Region();
        HBox.setHgrow(toolbarSpacer, Priority.ALWAYS);
        profileToolbar.getChildren().addAll(saveButton, revertButton, duplicateButton, deleteButton, toolbarSpacer);

        // Section: SERVER (address, credentials, notes).
        VBox serverSection = new VBox(4);
        serverSection.getStyleClass().add("section");
        serverSection.getChildren().add(sectionHeader("SERVER"));

        // Group row
        HBox groupRow = new HBox(10);
        Label groupLabel = new Label("Group:");
        groupField = new TextField();
        groupField.textProperty().addListener((obs, oldVal, newVal) -> listener.onFormChanged());
        groupRow.getChildren().addAll(groupLabel, groupField);
        HBox.setHgrow(groupField, Priority.ALWAYS);

        // Address row
        HBox addressRow = new HBox(10);
        Label addressLabel = new Label("Address:");
        addressField = new TextField("https://localhost:8443");
        addressField.setPromptText("https://server:port");
        addressField.textProperty().addListener((obs, oldVal, newVal) -> listener.onFormChanged());
        addressRow.getChildren().addAll(addressLabel, addressField);
        HBox.setHgrow(addressField, Priority.ALWAYS);

        // Credential row
        HBox credentialsRow = new HBox(10);
        Label usernameLabel = new Label("Username:");
        usernameField = new TextField();
        usernameField.textProperty().addListener((obs, oldVal, newVal) -> listener.onFormChanged());
        Label passwordLabel = new Label("Password:");
        passwordField = new PasswordField();
        passwordField.textProperty().addListener((obs, oldVal, newVal) -> listener.onFormChanged());
        credentialsRow.getChildren().addAll(usernameLabel, usernameField, passwordLabel, passwordField);
        HBox.setHgrow(usernameField, Priority.ALWAYS);
        HBox.setHgrow(passwordField, Priority.ALWAYS);

        // Section: RUNTIME (Java home, heap, JVM options).
        VBox runtimeSection = new VBox(4);
        runtimeSection.getStyleClass().add("section");
        runtimeSection.getChildren().add(sectionHeader("RUNTIME"));

        // Java Home row with radio buttons, combo box, and text field
        HBox javaHomeRow = new HBox(10);
        Label javaHomeLabel = new Label("Java Home:");
        ToggleGroup javaTypeGroup = new ToggleGroup();
        bundledJavaRadio = new RadioButton("Bundled");
        bundledJavaRadio.setToggleGroup(javaTypeGroup);
        bundledJavaRadio.setSelected(true);
        customJavaRadio = new RadioButton("Custom");
        customJavaRadio.setToggleGroup(javaTypeGroup);

        bundledJavaCombo = new ComboBox<>(FXCollections.observableArrayList(
                new BundledJava("Java 17"),
                new BundledJava("Java 8")
        ));
        bundledJavaCombo.getSelectionModel().select(0);
        bundledJavaCombo.setOnAction(e -> listener.onFormChanged());

        // Custom Java text field
        customJavaField = new TextField();
        customJavaField.setPromptText("Enter custom Java home path (e.g., /usr/lib/jvm/java-11)");
        customJavaField.setDisable(true); // Start disabled
        customJavaField.textProperty().addListener((obs, oldVal, newVal) -> listener.onFormChanged());

        javaHomeRow.getChildren().addAll(javaHomeLabel, bundledJavaRadio, customJavaRadio, bundledJavaCombo, customJavaField);
        HBox.setHgrow(bundledJavaCombo, Priority.ALWAYS);
        HBox.setHgrow(customJavaField, Priority.ALWAYS);

        // Heap Size row
        HBox heapSizeRow = new HBox(10);
        Label heapSizeLabel = new Label("Max Heap Size:");
        heapSizeCombo = new ComboBox<>(FXCollections.observableArrayList(
                new HeapMemory("256m", "256 MB"),
                new HeapMemory("512m", "512 MB"),
                new HeapMemory("1g", "1 GB"),
                new HeapMemory("2g", "2 GB"),
                new HeapMemory("4g", "4 GB")
        ));
        heapSizeCombo.getSelectionModel().select(1);
        heapSizeCombo.setOnAction(e -> listener.onFormChanged());
        heapSizeRow.getChildren().addAll(heapSizeLabel, heapSizeCombo);
        HBox.setHgrow(heapSizeCombo, Priority.ALWAYS);

        // Radio button event handlers to enable/disable appropriate fields
        bundledJavaRadio.setOnAction(e -> {
            updateJavaControlStates();
            listener.onFormChanged();
        });

        customJavaRadio.setOnAction(e -> {
            updateJavaControlStates();
            listener.onFormChanged();
        });

        // JVM options row
        HBox jvmOptionsRow = new HBox(10);
        Label jvmOptionsLabel = new Label("JVM Options:");
        jvmOptionsField = new TextField("");
        jvmOptionsField.textProperty().addListener((obs, oldVal, newVal) -> listener.onFormChanged());
        jvmOptionsRow.getChildren().addAll(jvmOptionsLabel, jvmOptionsField);
        HBox.setHgrow(jvmOptionsField, Priority.ALWAYS);

        // Notes row
        HBox notesRow = new HBox(10);
        Label notesLabel = new Label("Notes:");
        notesArea = new TextArea("");
        notesArea.setPromptText("Enter notes about this connection...");
        notesArea.setPrefRowCount(3);
        notesArea.setWrapText(true);
        notesArea.setMaxHeight(80);
        notesArea.textProperty().addListener((obs, oldVal, newVal) -> listener.onFormChanged());
        notesRow.getChildren().addAll(notesLabel, notesArea);
        notesRow.setAlignment(Pos.TOP_LEFT);
        HBox.setHgrow(notesArea, Priority.ALWAYS);

        HBox consoleRow = new HBox(10);
        Label consoleLabel = new Label("Show Java Console:");
        showConsoleCheckBox = new CheckBox();
        showConsoleCheckBox.setSelected(false);
        showConsoleCheckBox.setOnAction(e -> listener.onFormChanged());
        Label clearCacheLabel = new Label("Clear Java Cache:");
        clearCacheCheckBox = new CheckBox();
        clearCacheCheckBox.setSelected(false);
        clearCacheCheckBox.setOnAction(e -> listener.onFormChanged());
        trustSelfSignedCheckBox = new CheckBox("Trust self-signed certificate (insecure)");
        trustSelfSignedCheckBox.setSelected(false);
        trustSelfSignedCheckBox.setTooltip(new Tooltip(
                "Disables SSL certificate and hostname verification for this connection.\n" +
                "Only enable it for servers using self-signed certificates; it makes the\n" +
                "connection vulnerable to man-in-the-middle attacks."));
        trustSelfSignedCheckBox.setOnAction(e -> listener.onFormChanged());
        consoleRow.getChildren().addAll(consoleLabel, showConsoleCheckBox, clearCacheLabel, clearCacheCheckBox);

        // Security options row
        HBox securityRow = new HBox(10);
        securityRow.getChildren().addAll(trustSelfSignedCheckBox);
        securityRow.setAlignment(Pos.CENTER_LEFT);

        // "Close after launch" belongs to the profile but sits in the action bar;
        // the launcher places this control there.
        closeWindowCheckBox = new CheckBox("Close after launch");

        // Section: ACCESS & LAUNCH (tunnel, security flags, console, icon).
        VBox accessSection = new VBox(4);
        accessSection.getStyleClass().add("section");
        accessSection.getChildren().add(sectionHeader("ACCESS & LAUNCH"));

        // SSH tunnel row: optional "ssh -L ..." command to jump through a tunnel
        HBox sshTunnelRow = new HBox(10);
        Label sshTunnelLabel = new Label("SSH Tunnel:");
        sshTunnelField = new TextField();
        sshTunnelField.setPromptText("e.g. ssh -L 8443:mirth.prova.it:8443 root@node01.picopalla.it (leave empty for direct connection)");
        sshTunnelField.textProperty().addListener((obs, oldVal, newVal) -> {
            listener.onTunnelTextChanged();
            listener.onFormChanged();
        });
        sshTunnelField.setTooltip(new Tooltip(
                "Optional SSH local-port-forwarding command used to reach the server\n" +
                "through a tunnel (jump). Example:\n" +
                "  ssh -L 8443:mirth.prova.it:8443 root@node01.picopalla.it\n" +
                "Supported options: -L (required), -p <port>, -i <keyfile>, -N, -f.\n" +
                "At Launch an \"ssh -N\" process is started in the background and the\n" +
                "address is rewritten to http://localhost:<localport>; the tunnel is\n" +
                "closed automatically when BridgeLink exits.\n" +
                "Use Test to verify the command syntax and that the tunnel opens."));
        sshTunnelTestButton = new Button("Test");
        sshTunnelTestButton.setTooltip(new Tooltip("Opens the tunnel, verifies the port is listening, then closes it"));
        sshTunnelTestButton.setOnAction(e -> listener.onTestTunnel());
        useSshTunnelCheckBox = new CheckBox("Use SSH tunnel");
        useSshTunnelCheckBox.setSelected(true);
        useSshTunnelCheckBox.setTooltip(new Tooltip(
                "When checked, BridgeLink opens its own \"ssh -N\" forward at launch.\n" +
                "Uncheck when an external forward (e.g. stunnel) already exposes the local port:\n" +
                "BridgeLink will then connect through localhost:<localport> from your -L spec\n" +
                "instead of opening a competing ssh process."));
        useSshTunnelCheckBox.setOnAction(e -> listener.onFormChanged());
        sshTunnelRow.getChildren().addAll(sshTunnelLabel, sshTunnelField, sshTunnelTestButton, useSshTunnelCheckBox);
        HBox.setHgrow(sshTunnelField, Priority.ALWAYS);

        // Shown only when a tunnel is configured but no ssh client is in PATH:
        // Windows ships OpenSSH as an optional feature, so this is common there.
        sshTunnelHelp = new Label("OpenSSH client not found in PATH: the SSH tunnel needs it. "
                + "Windows: Settings \u2192 Apps \u2192 Optional features \u2192 add \"OpenSSH Client\" "
                + "(or run: winget install Microsoft.OpenSSH).");
        sshTunnelHelp.getStyleClass().add("field-warning");
        sshTunnelHelp.setWrapText(true);
        sshTunnelHelp.setVisible(false);
        sshTunnelHelp.setManaged(false);
        VBox sshTunnelBlock = new VBox(4, sshTunnelRow, sshTunnelHelp);

        // Icon selection row
        HBox iconRow = new HBox(10);
        Label iconSelectionLabel = new Label("Icon:");

        // Create icon button with default icon image
        iconButton = new Button();
        iconButton.setPrefSize(32, 32);
        iconButton.setMinSize(32, 32);
        iconButton.setMaxSize(32, 32);
        iconButton.getStyleClass().add("icon-button");

        // Set default icon
        ImageView defaultIconView = new ImageView(launcherIcon);
        defaultIconView.setFitWidth(24);
        defaultIconView.setFitHeight(24);
        defaultIconView.setPreserveRatio(true);
        iconButton.setGraphic(defaultIconView);
        iconButton.setOnAction(e -> listener.onPickIcon());

        iconRow.getChildren().addAll(iconSelectionLabel, iconButton);
        iconRow.setAlignment(Pos.CENTER_LEFT);

        serverSection.getChildren().addAll(groupRow, addressRow, credentialsRow, notesRow);
        runtimeSection.getChildren().addAll(javaHomeRow, heapSizeRow, jvmOptionsRow);
        accessSection.getChildren().addAll(sshTunnelBlock, securityRow, consoleRow, iconRow);

        // Empty state shown when no connection is selected.
        emptyState = new VBox(12);
        emptyState.getStyleClass().add("empty-state");
        ImageView emptyLogo = new ImageView(launcherIcon);
        emptyLogo.setFitHeight(48);
        emptyLogo.setPreserveRatio(true);
        Label emptyTitle = new Label("No server selected");
        emptyTitle.getStyleClass().add("empty-title");
        Label emptyHint = new Label("Pick a connection from the list, or create a new one to get started.");
        emptyHint.getStyleClass().add("empty-hint");
        Button emptyNewButton = new Button("New Connection");
        emptyNewButton.getStyleClass().add("btn-primary");
        emptyNewButton.setOnAction(e -> listener.onNew());
        emptyState.getChildren().addAll(emptyLogo, emptyTitle, emptyHint, emptyNewButton);

        detailForm.getChildren().addAll(profileToolbar, serverSection, runtimeSection, accessSection);
        // Start on the empty state; selecting a connection reveals the form.
        detailForm.setVisible(false);
        detailForm.setManaged(false);
    }

    /** Root node of the detail pane (form + empty state), to put in a ScrollPane. */
    public Node getRoot() {
        VBox detail = new VBox(0);
        detail.getStyleClass().add("detail");
        detail.getChildren().addAll(detailForm, emptyState);
        return detail;
    }

    private static Label sectionHeader(String text) {
        Label l = new Label(text);
        l.getStyleClass().add("section-title");
        return l;
    }

    /** Shows the form when a connection is selected, the empty state otherwise. */
    public void showForm(boolean visible) {
        detailForm.setVisible(visible);
        detailForm.setManaged(visible);
        emptyState.setVisible(!visible);
        emptyState.setManaged(!visible);
    }

    /** Resets every field to the defaults used when no connection is selected. */
    public void clear() {
        groupField.setText("");
        addressField.setText("");
        usernameField.setText("");
        passwordField.setText("");
        showConsoleCheckBox.setSelected(false);
        bundledJavaCombo.getSelectionModel().select(0);
        heapSizeCombo.getSelectionModel().select(1);
        jvmOptionsField.setText("");
        notesArea.setText("");
        sshTunnelField.setText("");
        useSshTunnelCheckBox.setSelected(true);
        clearCacheCheckBox.setSelected(false);
        trustSelfSignedCheckBox.setSelected(false);
        // Reset radio buttons to bundled and update control states
        bundledJavaRadio.setSelected(true);
        customJavaField.setText("");
        updateJavaControlStates();
    }

    /** Enables/disables the fields depending on whether a connection is selected. */
    public void setSelectedConnectionPresent(boolean isConnection) {
        groupField.setDisable(!isConnection);
        addressField.setDisable(!isConnection);
        usernameField.setDisable(!isConnection);
        passwordField.setDisable(!isConnection);
        jvmOptionsField.setDisable(!isConnection);
        notesArea.setDisable(!isConnection);
        sshTunnelField.setDisable(!isConnection);
        sshTunnelTestButton.setDisable(!isConnection);
        useSshTunnelCheckBox.setDisable(!isConnection);
        showConsoleCheckBox.setDisable(!isConnection);
        trustSelfSignedCheckBox.setDisable(!isConnection);

        // Don't directly control bundledJavaCombo and customJavaField here
        // Let updateJavaControlStates() handle them based on radio button selection
        // But disable radio buttons if no connection is selected
        bundledJavaRadio.setDisable(!isConnection);
        customJavaRadio.setDisable(!isConnection);

        // Only if no connection is selected, disable both Java controls
        if (!isConnection) {
            bundledJavaCombo.setDisable(true);
            heapSizeCombo.setDisable(true);
            customJavaField.setDisable(true);
        } else {
            heapSizeCombo.setDisable(false);
            // Let updateJavaControlStates() handle bundledJavaCombo and customJavaField
        }
    }

    /** Part of the launch lock: disables every editable control and profile action. */
    public void setEditingEnabled(boolean enabled) {
        groupField.setDisable(!enabled);
        addressField.setDisable(!enabled);
        usernameField.setDisable(!enabled);
        passwordField.setDisable(!enabled);
        heapSizeCombo.setDisable(!enabled);
        jvmOptionsField.setDisable(!enabled);
        notesArea.setDisable(!enabled);
        sshTunnelField.setDisable(!enabled);
        sshTunnelTestButton.setDisable(!enabled);
        useSshTunnelCheckBox.setDisable(!enabled);
        showConsoleCheckBox.setDisable(!enabled);
        clearCacheCheckBox.setDisable(!enabled);
        iconButton.setDisable(!enabled);
        saveButton.setDisable(!enabled);
        duplicateButton.setDisable(!enabled);
        deleteButton.setDisable(!enabled);

        // Handle Java controls specially - disable radio buttons if no connection selected
        bundledJavaRadio.setDisable(!enabled);
        customJavaRadio.setDisable(!enabled);

        if (!enabled) {
            // If no connection selected or launching, disable both Java controls
            bundledJavaCombo.setDisable(true);
            customJavaField.setDisable(true);
        } else {
            // If connection is selected and not launching, let updateJavaControlStates() handle the enables/disables
            updateJavaControlStates();
        }
    }

    public void updateJavaControlStates() {
        if (customJavaRadio.isSelected()) {
            bundledJavaCombo.setDisable(true);
            customJavaField.setDisable(false);
        } else {
            bundledJavaCombo.setDisable(false);
            customJavaField.setDisable(true);
        }
    }

    /** Fills the form from a saved connection. */
    public void loadFrom(Connection conn) {
        groupField.setText(org.apache.commons.lang3.StringUtils.defaultString(conn.getGroup()));
        addressField.setText(org.apache.commons.lang3.StringUtils.defaultString(conn.getAddress()));
        usernameField.setText(org.apache.commons.lang3.StringUtils.defaultString(conn.getUsername()));
        passwordField.setText(org.apache.commons.lang3.StringUtils.defaultString(conn.getPassword()));
        showConsoleCheckBox.setSelected(conn.isShowJavaConsole());

        String javaHomeBundledValue = conn.getJavaHomeBundledValue();
        for (BundledJava e : bundledJavaCombo.getItems()) {
            if (org.apache.commons.lang3.StringUtils.equalsIgnoreCase(e.getVersion(), javaHomeBundledValue)) {
                bundledJavaCombo.getSelectionModel().select(e);
                break;
            }
        }

        String heapSize = conn.getHeapSize();
        for (HeapMemory e : heapSizeCombo.getItems()) {
            if (org.apache.commons.lang3.StringUtils.equalsIgnoreCase(e.getValue(), heapSize)) {
                heapSizeCombo.getSelectionModel().select(e);
                break;
            }
        }
        jvmOptionsField.setText(org.apache.commons.lang3.StringUtils.defaultString(conn.getJvmOptions()));
        notesArea.setText(org.apache.commons.lang3.StringUtils.defaultString(conn.getNotes()));
        sshTunnelField.setText(org.apache.commons.lang3.StringUtils.defaultString(conn.getSshTunnelCommand()));
        useSshTunnelCheckBox.setSelected(!conn.isTunnelDisabled());
        closeWindowCheckBox.setSelected(conn.isCloseWindow());
        clearCacheCheckBox.setSelected(conn.isClearCacheJars());
        trustSelfSignedCheckBox.setSelected(conn.isTrustSelfSignedCertificate());

        // Handle custom Java home setting
        String customJavaHome = conn.getCustomJavaHome();
        customJavaField.setText(org.apache.commons.lang3.StringUtils.defaultString(customJavaHome));

        // Set radio button based on stored preference
        if (conn.isUseCustomJavaHome()) {
            customJavaRadio.setSelected(true);
        } else {
            bundledJavaRadio.setSelected(true);
        }

        // Ensure control states are properly set
        updateJavaControlStates();

        // Update icon UI - use tempSelectedIcon if set, otherwise use connection's icon
        String iconToDisplay = (tempSelectedIcon != null) ? tempSelectedIcon : conn.getIcon();
        updateIconButton(iconToDisplay);
    }

    /** Writes the live form values back into the connection model. */
    public void applyTo(Connection conn) {
        conn.setGroup(groupField.getText());
        conn.setAddress(addressField.getText());
        conn.setUsername(usernameField.getText());
        conn.setPassword(passwordField.getText());
        conn.setJavaHome(getJavaHome());
        conn.setJavaHomeBundledValue(bundledJavaCombo.getValue().toString());
        conn.setJavaFxHome("");
        conn.setHeapSize(heapSizeCombo.getValue().toString());
        conn.setJvmOptions(jvmOptionsField.getText());
        conn.setNotes(notesArea.getText());
        String tunnelCmd = sshTunnelField.getText().trim();
        conn.setSshTunnelCommand(tunnelCmd.isEmpty() ? null : tunnelCmd);
        conn.setTunnelDisabled(!useSshTunnelCheckBox.isSelected());

        // Apply temporary icon if it exists, otherwise keep existing icon
        if (tempSelectedIcon != null) {
            conn.setIcon(tempSelectedIcon);
            tempSelectedIcon = null; // Clear temporary icon after applying
        } else if (conn.getIcon() == null) {
            conn.setIcon("");
        }

        conn.setShowJavaConsole(showConsoleCheckBox.isSelected());
        conn.setSslProtocolsCustom(false);
        conn.setSslProtocols("");
        conn.setSslCipherSuitesCustom(false);
        conn.setSslCipherSuites("");
        conn.setUseLegacyDHSettings(false);
        conn.setTrustSelfSignedCertificate(trustSelfSignedCheckBox.isSelected());
        conn.setCloseWindow(closeWindowCheckBox.isSelected());
        conn.setClearCacheJars(clearCacheCheckBox.isSelected());

        // Always save custom Java home value if it exists, regardless of radio selection
        String customJavaPath = customJavaField.getText().trim();
        if (!customJavaPath.isEmpty()) {
            conn.setCustomJavaHome(customJavaPath);
        } else {
            conn.setCustomJavaHome(null);
        }

        // Save the radio button selection state
        conn.setUseCustomJavaHome(customJavaRadio.isSelected());
    }

    /** "BUNDLED" or "CUSTOM", as stored in the connection model. */
    public String getJavaHome() {
        if (customJavaRadio != null && customJavaRadio.isSelected()) {
            return "CUSTOM";
        } else {
            return "BUNDLED";
        }
    }

    /** Snapshot of every form value compared to detect unsaved changes. */
    public Map<String, Object> captureValues(String currentIcon) {
        Map<String, Object> values = new HashMap<>();
        values.put("group", groupField.getText());
        values.put("address", addressField.getText());
        values.put("username", usernameField.getText());
        values.put("password", passwordField.getText());
        values.put("javaHome", getJavaHome());
        values.put("javaHomeBundledValue", bundledJavaCombo.getValue() != null ? bundledJavaCombo.getValue().toString() : "");
        values.put("customJavaHome", customJavaField.getText());
        values.put("useCustomJavaHome", customJavaRadio.isSelected());
        values.put("heapSize", heapSizeCombo.getValue() != null ? heapSizeCombo.getValue().toString() : "");
        values.put("jvmOptions", jvmOptionsField.getText());
        values.put("notes", notesArea.getText());
        values.put("sshTunnelCommand", sshTunnelField.getText().trim());
        values.put("useSshTunnel", useSshTunnelCheckBox.isSelected());
        values.put("showJavaConsole", showConsoleCheckBox.isSelected());
        values.put("trustSelfSignedCertificate", trustSelfSignedCheckBox.isSelected());
        values.put("closeWindow", closeWindowCheckBox.isSelected());
        values.put("clearCacheJars", clearCacheCheckBox.isSelected());
        values.put("icon", currentIcon != null ? currentIcon : "");
        return values;
    }

    /** Updates the icon preview (the connection model is untouched until save). */
    public void updateIconButton(String iconFileName) {
        ImageView iconView;

        if (iconFileName != null && !iconFileName.trim().isEmpty()) {
            try {
                // Check if it's BridgeLink.png, load from /images/ resource
                if (iconFileName.equals("BridgeLink.png")) {
                    iconView = new ImageView(bridgeLinkIcon);
                } else {
                    // Load from data/icons folder for other icons (name validated).
                    File iconFile = IconNames.resolve(new File(dataFolder, "icons"), iconFileName);
                    if (iconFile != null && iconFile.isFile()) {
                        Image customIcon = new Image(iconFile.toURI().toString());
                        iconView = new ImageView(customIcon);
                    } else {
                        iconView = new ImageView(bridgeLinkIcon);
                    }
                }
            } catch (Exception e) {
                iconView = new ImageView(bridgeLinkIcon);
            }
        } else {
            iconView = new ImageView(bridgeLinkIcon);
        }

        iconView.setFitWidth(24);
        iconView.setFitHeight(24);
        iconView.setPreserveRatio(true);
        iconButton.setGraphic(iconView);
    }

    public String getTempSelectedIcon() {
        return tempSelectedIcon;
    }

    public void setTempSelectedIcon(String icon) {
        this.tempSelectedIcon = icon;
    }

    public void setSshHelpVisible(boolean visible) {
        sshTunnelHelp.setVisible(visible);
        sshTunnelHelp.setManaged(visible);
    }

    // ------------------------------------------------------------- accessors

    public TextField getGroupField() {
        return groupField;
    }

    public TextField getAddressField() {
        return addressField;
    }

    public TextField getUsernameField() {
        return usernameField;
    }

    public PasswordField getPasswordField() {
        return passwordField;
    }

    public ComboBox<BundledJava> getBundledJavaCombo() {
        return bundledJavaCombo;
    }

    public ComboBox<HeapMemory> getHeapSizeCombo() {
        return heapSizeCombo;
    }

    public TextField getJvmOptionsField() {
        return jvmOptionsField;
    }

    public TextArea getNotesArea() {
        return notesArea;
    }

    public RadioButton getBundledJavaRadio() {
        return bundledJavaRadio;
    }

    public RadioButton getCustomJavaRadio() {
        return customJavaRadio;
    }

    public TextField getCustomJavaField() {
        return customJavaField;
    }

    public CheckBox getShowConsoleCheckBox() {
        return showConsoleCheckBox;
    }

    public CheckBox getClearCacheCheckBox() {
        return clearCacheCheckBox;
    }

    public CheckBox getTrustSelfSignedCheckBox() {
        return trustSelfSignedCheckBox;
    }

    public CheckBox getCloseWindowCheckBox() {
        return closeWindowCheckBox;
    }

    public TextField getSshTunnelField() {
        return sshTunnelField;
    }

    public Button getSshTunnelTestButton() {
        return sshTunnelTestButton;
    }

    public CheckBox getUseSshTunnelCheckBox() {
        return useSshTunnelCheckBox;
    }

    public Button getIconButton() {
        return iconButton;
    }

    public Button getSaveButton() {
        return saveButton;
    }

    public Button getRevertButton() {
        return revertButton;
    }

    public Button getDuplicateButton() {
        return duplicateButton;
    }

    public Button getDeleteButton() {
        return deleteButton;
    }
}
