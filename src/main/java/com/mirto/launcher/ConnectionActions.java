package com.mirto.launcher;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import javafx.collections.ObservableList;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.TreeItem;
import javafx.scene.image.Image;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Connection lifecycle actions: new/save/duplicate/delete, import/export, revert
 * and the dirty-state tracking behind Save/Revert.
 *
 * <p>All UI state lives in {@link ConnectionForm} and {@link RailView}; this class
 * coordinates them with the persistence layer and the connection model.
 */
public class ConnectionActions {

    private static final Logger LOG = LoggerFactory.getLogger(ConnectionActions.class);

    private final Stage owner;
    private final Image launcherIcon;
    private final Image bridgeLinkIcon;
    private final ObservableList<Connection> connections;
    private final ConnectionStore connectionStore;
    private final ConnectionHealth connectionHealth;
    private final ConnectionForm form;
    private final RailView rail;
    private final BooleanSupplier launching;
    private final Runnable onFormStateChanged;
    private final Consumer<String> alert;
    private final File dataFolder;

    /** Snapshot of the selected connection's form values at load/save time. */
    private Map<String, Object> loadedSnapshot;

    public ConnectionActions(Stage owner, Image launcherIcon, Image bridgeLinkIcon,
                             ObservableList<Connection> connections, ConnectionStore connectionStore,
                             ConnectionHealth connectionHealth, ConnectionForm form, RailView rail,
                             BooleanSupplier launching, Runnable onFormStateChanged,
                             Consumer<String> alert, File dataFolder) {
        this.owner = owner;
        this.launcherIcon = launcherIcon;
        this.bridgeLinkIcon = bridgeLinkIcon;
        this.connections = connections;
        this.connectionStore = connectionStore;
        this.connectionHealth = connectionHealth;
        this.form = form;
        this.rail = rail;
        this.launching = launching;
        this.onFormStateChanged = onFormStateChanged;
        this.alert = alert;
        this.dataFolder = dataFolder;
    }

    // ------------------------------------------------------ selection / dirty

    /** Applies a tree selection change to the form and the profile buttons. */
    public void handleSelectionChanged(Connection selectedConn, boolean connectionChanged) {
        boolean isConnection = selectedConn != null && selectedConn.getAddress() != null;

        // Only clear temporary icon when switching to a different connection
        if (connectionChanged) {
            form.setTempSelectedIcon(null);
        }

        if (isConnection) {
            form.loadFrom(selectedConn);
            takeSnapshot();
        } else {
            form.clear();
            loadedSnapshot = null;
        }

        form.getSaveButton().setDisable(true);
        form.getRevertButton().setDisable(true);
        form.getDuplicateButton().setDisable(!isConnection);
        form.getDeleteButton().setDisable(!isConnection);
        onFormStateChanged.run();
        form.showForm(isConnection);
        form.setSelectedConnectionPresent(isConnection);
        rail.setExportDisabled(connections.isEmpty());
    }

    /** Keeps Save/Revert in sync with the live form and the readiness strip. */
    public void updateSaveButtonState() {
        // Keep the Time Out strip and Launch availability in sync with every form change.
        onFormStateChanged.run();

        if (launching.getAsBoolean()) {
            form.getSaveButton().setDisable(true);
            return;
        }

        TreeItem<Connection> selectedItem = rail.getSelectedItem();
        if (selectedItem == null) {
            form.getSaveButton().setDisable(true);
            form.setTempSelectedIcon(null); // Clear temp icon if no selection
            return;
        }

        Connection selected = selectedItem.getValue();
        if (selected == null) {
            form.getSaveButton().setDisable(true);
            form.setTempSelectedIcon(null); // Clear temp icon if no connection
            return;
        }

        String currentIcon = currentIcon(selected);
        String originalIcon = selected.getIcon();
        LOG.debug("Original Icon: {}, Current Icon: {}", originalIcon, currentIcon);

        // Compare the live form against the snapshot taken when the connection
        // was loaded (or right after the last save). This keeps the list of
        // compared fields in one single place.
        boolean unchanged = !isDirty();
        form.getSaveButton().setDisable(unchanged);
        form.getRevertButton().setDisable(unchanged || launching.getAsBoolean());
    }

    /** Takes a snapshot of the current form so later edits can be detected. */
    public void takeSnapshot() {
        TreeItem<Connection> selectedItem = rail.getSelectedItem();
        String icon = "";
        if (selectedItem != null && selectedItem.getValue() != null
                && selectedItem.getValue().getAddress() != null) {
            icon = currentIcon(selectedItem.getValue());
        }
        loadedSnapshot = form.captureValues(icon);
    }

    /** @return true when the form differs from the last snapshot taken. */
    public boolean isDirty() {
        Map<String, Object> snapshot = loadedSnapshot;
        if (snapshot == null) {
            return false;
        }
        TreeItem<Connection> selectedItem = rail.getSelectedItem();
        String icon = "";
        if (selectedItem != null && selectedItem.getValue() != null
                && selectedItem.getValue().getAddress() != null) {
            icon = currentIcon(selectedItem.getValue());
        }
        return !form.captureValues(icon).equals(snapshot);
    }

    private String currentIcon(Connection selected) {
        // Return temporary icon if it exists, otherwise return the saved icon
        if (form.getTempSelectedIcon() != null) {
            return form.getTempSelectedIcon();
        }
        return selected != null ? selected.getIcon() : "";
    }

    // -------------------------------------------------------------- actions

    public void createNewConnection() {
        if (launching.getAsBoolean()) {
            return;
        }
        String newName = "New Connection";
        int counter = 1;
        while (nameExists(newName)) {
            newName = "New Connection " + counter++;
        }

        TextInputDialog dialog = new TextInputDialog(newName);
        dialog.setTitle("New Connection");
        dialog.setHeaderText("Enter connection name:");
        Stage dialogStage = (Stage) dialog.getDialogPane().getScene().getWindow();
        dialogStage.getIcons().add(launcherIcon);

        dialog.showAndWait().ifPresent(name -> {
            addConnectionWithName(name);
            rail.refresh();
            Connection newConn = connections.stream()
                    .filter(conn -> conn.getName().equals(name))
                    .findFirst()
                    .orElse(null);
            if (newConn != null) {
                TreeItem<Connection> newItem = rail.findItem(newConn);
                if (newItem != null) {
                    rail.select(newItem);
                }
            }
        });
    }

    private void addConnectionWithName(String name) {
        if (StringUtils.isNotBlank(name)) {
            String finalName = name;
            int cnt = 1;
            while (nameExists(finalName)) {
                finalName = name + " Copy " + cnt++;
            }
            addConnection(finalName, "", "BUNDLED", "Java 17", "", "512m", "", false, "", false, "", false, "", "", "", "", false, "", false, "");
        }
    }

    public void saveCurrentConnection() {
        if (launching.getAsBoolean()) {
            return;
        }
        TreeItem<Connection> selectedItem = rail.getSelectedItem();
        if (selectedItem != null && selectedItem.getValue().getAddress() != null) {
            Connection currentConnection = selectedItem.getValue();

            form.applyTo(currentConnection);
            rail.refresh();
            rail.getTree().refresh();
            form.getSaveButton().setDisable(true);
            saveConnections();
            takeSnapshot(); // changes are persisted: reset the dirty state

            TreeItem<Connection> newSelectedItem = rail.findItem(currentConnection);
            if (newSelectedItem != null) {
                rail.select(newSelectedItem);
            }

            // Ensure the Java control states remain correct after saving
            form.updateJavaControlStates();
        }
    }

    public void duplicateConnection() {
        if (launching.getAsBoolean()) {
            return;
        }
        TextInputDialog dialog = new TextInputDialog("New Connection");
        dialog.setTitle("Duplicate Connection");
        dialog.setHeaderText("Enter new connection name:");
        Stage dialogStage = (Stage) dialog.getDialogPane().getScene().getWindow();
        dialogStage.getIcons().add(launcherIcon);

        dialog.showAndWait().ifPresent(name -> {
            if (StringUtils.isNotBlank(name)) {
                TreeItem<Connection> selectedItem = rail.getSelectedItem();
                Connection source = (selectedItem != null) ? selectedItem.getValue() : null;

                String finalName = name;
                int cnt = 1;
                while (nameExists(finalName)) {
                    finalName = name + " Copy " + cnt++;
                }
                // Duplicate the selected connection preserving all its properties
                // (icon, group, JVM options, notes, ...), overriding only id and name.
                Connection newConn;
                if (source != null && source.getAddress() != null) {
                    newConn = new Connection(source);
                } else {
                    newConn = new Connection();
                    form.applyTo(newConn);
                }
                newConn.setId(UUID.randomUUID().toString());
                newConn.setName(finalName);
                connections.add(newConn);
                rail.refresh();
                saveConnections();
                rail.select(newConn);
            }
        });
    }

    public void deleteCurrentConnection() {
        if (launching.getAsBoolean()) {
            return;
        }
        TreeItem<Connection> selectedItem = rail.getSelectedItem();
        if (selectedItem != null && selectedItem.getValue().getAddress() != null) {
            Connection selected = selectedItem.getValue();
            String originalGroup = StringUtils.isBlank(selected.getGroup()) ? "Ungrouped" : selected.getGroup();

            Alert alertDialog = new Alert(Alert.AlertType.CONFIRMATION);
            alertDialog.setTitle("Delete Connection");
            alertDialog.setHeaderText("Confirm deletion?");
            Stage dialogStage = (Stage) alertDialog.getDialogPane().getScene().getWindow();
            dialogStage.getIcons().add(launcherIcon);

            alertDialog.showAndWait().ifPresent(response -> {
                if (response == ButtonType.OK) {
                    connections.remove(selected);
                    if (connectionHealth != null) {
                        connectionHealth.forget(selected); // stop probing a deleted connection
                    }
                    rail.refresh();
                    saveConnections();

                    if (!connections.isEmpty()) {
                        TreeItem<Connection> newGroupItem = null;
                        for (TreeItem<Connection> groupItem : rail.getGroupItems()) {
                            if (StringUtils.equals(groupItem.getValue().getGroup(), originalGroup)) {
                                newGroupItem = groupItem;
                                break;
                            }
                        }

                        if (newGroupItem != null && !newGroupItem.getChildren().isEmpty()) {
                            rail.select(newGroupItem.getChildren().get(0));
                        } else if (!rail.getGroupItems().isEmpty()) {
                            TreeItem<Connection> firstGroup = rail.getGroupItems().get(0);
                            if (!firstGroup.getChildren().isEmpty()) {
                                rail.select(firstGroup.getChildren().get(0));
                            } else {
                                rail.clearSelection();
                            }
                        } else {
                            rail.clearSelection();
                        }
                    } else {
                        rail.clearSelection();
                    }
                }
            });
        }
    }

    /** Persists an inline rename, rejecting duplicate names. */
    public void handleRename(Connection conn) {
        if (conn == null || conn.getAddress() == null) {
            return;
        }
        String newName = StringUtils.trim(conn.getName());
        boolean exists = connections.stream().anyMatch(c ->
                !StringUtils.equals(c.getId(), conn.getId()) &&
                        StringUtils.equalsIgnoreCase(c.getName(), newName));
        if (!exists) {
            conn.setName(newName);
            saveConnections();
            rail.refresh();
        } else {
            // Name clash: the stored name stays untouched; rebuild the tree so
            // the cell shows the real value again, then tell the user why.
            rail.refresh();
            alert.accept("A connection with that name already exists.");
        }
    }

    public void revertChanges() {
        if (launching.getAsBoolean()) {
            return;
        }
        Connection selected = rail.getSelectedConnection();
        if (selected == null) {
            return;
        }
        form.setTempSelectedIcon(null); // drop any pending icon selection
        form.loadFrom(selected);
        takeSnapshot();
        form.getSaveButton().setDisable(true);
        form.getRevertButton().setDisable(true);
        rail.getTree().refresh(); // cell tooltips are derived from the notes field
    }

    /** Opens the icon picker for the selected connection. */
    public void pickIcon() {
        if (rail.getSelectedConnection() == null) {
            return;
        }
        IconSelectionDialog iconDialog = new IconSelectionDialog(
                owner,
                dataFolder,
                bridgeLinkIcon,
                this::applyIconSelection
        );
        iconDialog.show();
    }

    private void applyIconSelection(String iconFileName) {
        if (rail.getSelectedConnection() == null) {
            return;
        }
        // Store the temporarily selected icon (don't update connection yet)
        form.setTempSelectedIcon(iconFileName != null ? iconFileName : "");

        // Update icon button to show the new selection
        form.updateIconButton(iconFileName);

        // Enable save button since icon changed
        updateSaveButtonState();
    }

    // ------------------------------------------------------- import/export

    public void importConnections() {
        if (launching.getAsBoolean()) return;

        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle("Import Connections");
        fileChooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter("JSON Files", "*.json")
        );
        File file = fileChooser.showOpenDialog(owner);

        if (file != null) {
            try {
                // Explicit UTF-8: the platform default charset must not affect import.
                String content = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                ObjectMapper objectMapper = new ObjectMapper();
                List<Connection> importedConnections = objectMapper.readValue(content,
                        new TypeReference<List<Connection>>() {});

                // Handle duplicate names
                for (Connection conn : importedConnections) {
                    String baseName = conn.getName();
                    String newName = baseName;
                    int counter = 1;
                    while (nameExists(newName)) {
                        newName = baseName + " (Imported " + counter++ + ")";
                    }
                    conn.setName(newName);
                    // Import icons with conflict resolution: if the icon file already
                    // exists in the local icons folder, append a counter to avoid
                    // clobbering an existing icon that a different connection may reference.
                    String importedIcon = IconNames.safe(conn.getIcon());
                    if (importedIcon == null) {
                        // Missing or hostile icon name (e.g. "../../jre/bin/java"): drop it
                        // instead of reading or writing outside the icons folder.
                        conn.setIcon("");
                    } else {
                        File iconFolder = new File(dataFolder, "icons");
                        File sourceIcon = IconNames.resolve(new File(file.getParentFile(), "icons"), importedIcon);
                        if (sourceIcon != null && sourceIcon.isFile()) {
                            iconFolder.mkdirs();
                            File targetIcon = IconNames.resolve(iconFolder, importedIcon);
                            if (targetIcon != null && targetIcon.exists()) {
                                // Conflict: pick a unique name by appending a counter.
                                int dot = importedIcon.lastIndexOf('.');
                                String namePart = dot > 0 ? importedIcon.substring(0, dot) : importedIcon;
                                String extPart = dot > 0 ? importedIcon.substring(dot) : "";
                                int iconCounter = 1;
                                File conflictTarget;
                                do {
                                    String candidateName = namePart + "_imported" + iconCounter + extPart;
                                    conflictTarget = IconNames.resolve(iconFolder, candidateName);
                                    iconCounter++;
                                } while (conflictTarget != null && conflictTarget.exists());
                                targetIcon = conflictTarget;
                            }
                            if (targetIcon != null) {
                                Files.copy(sourceIcon.toPath(), targetIcon.toPath(), StandardCopyOption.REPLACE_EXISTING);
                                conn.setIcon(targetIcon.getName());
                            }
                        } else {
                            conn.setIcon("");
                        }
                    }
                    conn.setId(UUID.randomUUID().toString()); // Generate new unique ID
                    connections.add(conn);
                }

                rail.refresh();
                saveConnections();
            } catch (IOException e) {
                alert.accept("Failed to import connections: " + e.getMessage());
            }
        }
    }

    public void exportConnections() {
        if (launching.getAsBoolean() || connections.isEmpty()) return;

        // Derive the scoping options from the current tree selection: a selected
        // connection node offers itself and its group, a selected group node
        // offers that group.
        Connection selectedConnection = null;
        String selectedGroup = null;
        TreeItem<Connection> selectedItem = rail.getSelectedItem();
        if (selectedItem != null && selectedItem.getValue() != null) {
            Connection value = selectedItem.getValue();
            if (value.getAddress() != null) { // connection node
                selectedConnection = value;
                if (StringUtils.isNotBlank(value.getGroup())) {
                    selectedGroup = value.getGroup();
                }
            } else if (StringUtils.isNotBlank(value.getGroup())) { // group node
                selectedGroup = value.getGroup();
            }
        }

        ExportOptionsDialog exportDialog = new ExportOptionsDialog(owner, launcherIcon,
                selectedConnection != null ? selectedConnection.getName() : null, selectedGroup);
        if (!exportDialog.showAndWait()) return;

        List<Connection> toExport;
        String baseName;
        switch (exportDialog.getScope()) {
            case SELECTED_CONNECTION:
                if (selectedConnection == null) { // defensive: option was disabled
                    toExport = connections;
                    baseName = "all_connections";
                } else {
                    toExport = new ArrayList<>();
                    toExport.add(selectedConnection);
                    baseName = sanitizeFileName(selectedConnection.getName());
                }
                break;
            case SELECTED_GROUP:
                final String group = selectedGroup != null ? selectedGroup : "";
                toExport = new ArrayList<>();
                for (Connection conn : connections) {
                    if (group.equals(conn.getGroup())) {
                        toExport.add(conn);
                    }
                }
                baseName = sanitizeFileName(group) + "_connections";
                break;
            case ALL:
            default:
                toExport = connections;
                baseName = "all_connections";
        }

        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle("Export Connections");
        fileChooser.getExtensionFilters().add(
                new FileChooser.ExtensionFilter("JSON Files", "*.json")
        );
        fileChooser.setInitialFileName(baseName + ".json");
        File file = fileChooser.showSaveDialog(owner);

        if (file != null) {
            writeConnectionsToFile(file, toExport, exportDialog.isExportWithCredential());
        }
    }

    /** Makes a connection/group name safe for use as a file name. */
    private static String sanitizeFileName(String name) {
        String s = StringUtils.isBlank(name) ? "connection" : name.trim();
        return s.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private void writeConnectionsToFile(File file, List<Connection> connections, boolean withCredential) {
        try {
            ObjectMapper objectMapper = new ObjectMapper();
            if (!withCredential) {
                List<Connection> sanitized = new ArrayList<>();
                for (Connection conn : connections) {

                    Connection copy = new Connection(
                            conn.getId(), conn.getName(), conn.getAddress(),
                            conn.getJavaHome(), conn.getJavaHomeBundledValue(), conn.getJavaFxHome(),
                            conn.getHeapSize(), conn.getIcon(), conn.isShowJavaConsole(),
                            conn.isSslProtocolsCustom(), conn.getSslProtocols(),
                            conn.isSslCipherSuitesCustom(), conn.getSslCipherSuites(),
                            conn.isUseLegacyDHSettings(), "", "",
                            conn.getGroup(), conn.getJvmOptions(), conn.isCloseWindow(),
                            conn.isClearCacheJars(), conn.getCustomJavaHome(), conn.isUseCustomJavaHome(),
                            conn.getNotes());
                    sanitized.add(copy);
                }
                objectMapper.writeValue(file, sanitized);
            } else {
                objectMapper.writeValue(file, connections);
            }
        } catch (IOException e) {
            alert.accept("Failed to export connections: " + e.getMessage());
        }
    }

    // --------------------------------------------------------------- helpers

    /** Persists every connection (passwords are encrypted by the store). */
    public void saveConnections() {
        if (connectionStore == null) {
            return; // startup not finished yet
        }
        try {
            // Passwords are encrypted at rest here (AES-GCM): the on-disk file never
            // contains the clear-text credentials the form holds in memory.
            connectionStore.save(this.connections);
        } catch (IOException e) {
            alert.accept("Unable to save connections: " + e.getMessage());
        }
    }

    private boolean nameExists(String name) {
        return connections.stream().anyMatch(conn -> StringUtils.equalsIgnoreCase(name, conn.getName()));
    }

    private void addConnection(String name, String address, String javaHome, String javaHomeBundledValue,
                               String javaFxHome, String heapSize, String icon, boolean showJavaConsole,
                               String sslProtocols, boolean sslProtocolsCustom, String sslCipherSuites,
                               boolean useLegacyDHSettings, String username, String password, String group,
                               String jvmOptions, boolean closeWindow, String customJavaHome,
                               boolean useCustomJavaHome, String notes) {
        Connection conn = new Connection(UUID.randomUUID().toString(), name, address, javaHome,
                javaHomeBundledValue, javaFxHome, heapSize, icon, showJavaConsole,
                sslProtocolsCustom, sslProtocols, false, sslCipherSuites, useLegacyDHSettings,
                username, password, group, jvmOptions, closeWindow, false, customJavaHome, useCustomJavaHome, notes);
        this.connections.add(conn);
        rail.refresh(); // Update tree after adding
        saveConnections();
        rail.select(conn);
        this.form.getSaveButton().setDisable(true);
    }
}
