package com.mirto.launcher;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.SelectionModel;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeCell;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.control.cell.TextFieldTreeCell;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.util.StringConverter;
import org.apache.commons.lang3.StringUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;

/**
 * Left rail of the "Time Out" shell: brand header + theme toggle, filter, sort,
 * the connection tree and the profile actions (new/import/export/refresh).
 *
 * <p>The rail only renders the connections it is given and forwards user intents
 * to its {@link Listener}; loading, saving and validation live in
 * {@code ConnectionActions}.
 */
public class RailView {

    /** Intents the rail forwards to the controller. */
    public interface Listener {
        void onNew();
        void onImport();
        void onExport();
        void onRefreshStatus();
        /** Packs the launcher log, the client logs and the JVM crash files into one zip. */
        void onCollectLogs();
        void onThemeToggled(boolean dark);
        void onLaunchSelected();
        /** Inline rename committed in the tree; validation/persistence is the controller's job. */
        void onRenameCommitted(Connection conn);
    }

    private final ObservableList<Connection> connections;
    private final ConnectionHealth connectionHealth;
    private final File dataFolder;
    private final BooleanSupplier launching;
    private final Listener listener;

    private final VBox root;
    private final TreeView<Connection> treeView;
    private final TextField filterField;
    private final ComboBox<String> sortCombo;
    private final ToggleButton themeToggleButton;
    private final Button newButton;
    private final Button importButton;
    private final Button exportButton;
    private final Button healthRefreshButton;
    private final Button collectLogsButton;

    public RailView(Image launcherIcon, String version, ObservableList<Connection> connections,
                    ConnectionHealth connectionHealth, File dataFolder, BooleanSupplier launching,
                    Listener listener) {
        this.connections = connections;
        this.connectionHealth = connectionHealth;
        this.dataFolder = dataFolder;
        this.launching = launching;
        this.listener = listener;

        root = new VBox(10);
        root.getStyleClass().add("rail");
        root.setPrefWidth(300);
        root.setMinWidth(260);

        // Brand header + theme toggle.
        HBox railHeader = new HBox(8);
        railHeader.getStyleClass().add("rail-header");
        ImageView railLogo = new ImageView(launcherIcon);
        railLogo.setFitHeight(28);
        railLogo.setPreserveRatio(true);
        VBox titleBox = new VBox(1);
        Label appTitle = new Label("Mirto-Launcher");
        appTitle.getStyleClass().add("app-title");
        Label appVersionLabel = new Label("v" + version);
        appVersionLabel.getStyleClass().add("app-version");
        titleBox.getChildren().addAll(appTitle, appVersionLabel);
        HBox.setHgrow(titleBox, Priority.ALWAYS);

        themeToggleButton = new ToggleButton(ThemeManager.isDark() ? "Dark" : "Light");
        themeToggleButton.setSelected(ThemeManager.isDark());
        themeToggleButton.setTooltip(new Tooltip("Switch between light and dark themes"));
        themeToggleButton.setOnAction(e -> {
            boolean dark = themeToggleButton.isSelected();
            listener.onThemeToggled(dark);
            themeToggleButton.setText(dark ? "Dark" : "Light");
        });
        railHeader.getChildren().addAll(railLogo, titleBox, themeToggleButton);

        // Sort dropdown: controls the order of groups and connections in the tree.
        Label sortLabel = new Label("Sort:");
        sortLabel.getStyleClass().add("rail-section-label");
        sortLabel.setPadding(new Insets(4, 16, 0, 16));
        sortCombo = new ComboBox<>(FXCollections.observableArrayList(
                "Name", "Group", "Last launched", "Added date"
        ));
        sortCombo.getSelectionModel().select(0);
        sortCombo.setOnAction(e -> updateTreeViewWithSort(sortCombo.getSelectionModel().getSelectedItem()));
        sortCombo.setPrefWidth(100);
        sortCombo.setPromptText("Sort by");
        HBox sortWrap = new HBox(sortLabel, sortCombo);
        sortWrap.setPadding(new Insets(0, 16, 4, 16));

        Label connectionsLabel = new Label("CONNECTIONS");
        connectionsLabel.getStyleClass().add("rail-section-label");
        connectionsLabel.setPadding(new Insets(4, 16, 0, 16));

        filterField = new TextField();
        filterField.getStyleClass().add("filter-field");
        filterField.setPromptText("Filter connections...");
        filterField.setPrefWidth(200);
        filterField.setMinWidth(200);
        filterField.setMaxWidth(200);
        filterField.textProperty().addListener((obs, oldVal, newVal) -> updateTreeViewWithFilter(newVal));
        // Ctrl+F (or Cmd+F on macOS) moves the focus to the filter field
        filterField.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
            if ((event.isControlDown() || event.isMetaDown()) && event.getCode() == javafx.scene.input.KeyCode.F) {
                filterField.requestFocus();
                filterField.positionCaret(filterField.getText().length());
                event.consume();
            }
        });
        HBox filterWrap = new HBox(filterField);
        filterWrap.setPadding(new Insets(0, 16, 8, 16));
        root.getChildren().addAll(railHeader, sortWrap, connectionsLabel, filterWrap);

        // Connection tree.
        treeView = new TreeView<>();
        treeView.setEditable(true);
        // Preferred height so the "fit to content" window sizing below always
        // leaves a usable list of connections visible; Vgrow still expands it.
        treeView.setPrefHeight(240);
        VBox.setVgrow(treeView, Priority.ALWAYS);

        // Cell factory for editing names and showing icon + reachability dot.
        treeView.setCellFactory(tv -> {
            TreeCell<Connection> cell = new TextFieldTreeCell<Connection>(new StringConverter<Connection>() {
                @Override
                public String toString(Connection conn) {
                    if (conn == null) return "";
                    if (conn.getAddress() != null) { // Connection node
                        return conn.getName() != null ? conn.getName() : "";
                    } else { // Group node
                        return conn.getGroup() != null ? conn.getGroup() : "Ungrouped";
                    }
                }

                @Override
                public Connection fromString(String string) {
                    TreeItem<Connection> item = treeView.getSelectionModel().getSelectedItem();
                    if (item != null && item.getValue() != null && item.getValue().getAddress() != null) {
                        Connection conn = item.getValue();
                        conn.setName(string);
                        return conn;
                    }
                    return null;
                }
            }) {
                @Override
                public void updateItem(Connection item, boolean empty) {
                    super.updateItem(item, empty);
                    if (item != null && !empty && item.getIcon() != null && !item.getIcon().trim().isEmpty()) {
                        String iconName = item.getIcon();
                        Image iconImage = null;

                        // Check if it's BridgeLink.png, load from /images/ resource
                        if (iconName.equals("BridgeLink.png")) {
                            try {
                                iconImage = new Image(getClass().getResourceAsStream("/images/BridgeLink.png"));
                            } catch (Exception e) {
                                // Fallback to default icon if resource fails
                            }
                        } else {
                            // Load from data/icons folder for other icons. The name comes
                            // from the profile file, so it is validated before use.
                            File icon = IconNames.resolve(new File(dataFolder, "icons"), iconName);
                            if (icon != null && icon.isFile()) {
                                try {
                                    iconImage = new Image(icon.toURI().toString());
                                } catch (Exception e) {
                                    // Failed to load file icon
                                }
                            }
                        }

                        // Health status mark (drawn circle, shown once the connection has been probed)
                        Node healthGraphic = null;
                        if (connectionHealth != null) {
                            ConnectionHealth.Status hs = connectionHealth.getStatus(item);
                            if (hs == ConnectionHealth.Status.REACHABLE || hs == ConnectionHealth.Status.UNREACHABLE) {
                                Circle dot = new Circle(4);
                                dot.setFill(hs == ConnectionHealth.Status.REACHABLE
                                        ? Color.web("#3FA35C") : Color.web("#D24B3E"));
                                healthGraphic = dot;
                            }
                        }

                        if (iconImage != null) {
                            ImageView value = new ImageView(iconImage);
                            value.setPreserveRatio(true);
                            value.setFitHeight(15);
                            if (healthGraphic != null) {
                                HBox graphic = new HBox(3, value, healthGraphic);
                                graphic.setAlignment(Pos.CENTER_LEFT);
                                setGraphic(graphic);
                            } else {
                                setGraphic(value);
                            }
                        } else if (healthGraphic != null) {
                            setGraphic(healthGraphic);
                        } else {
                            setGraphic(null);
                        }
                    } else {
                        setGraphic(null);
                    }

                    // Show the connection notes (and address) as a tooltip on hover
                    if (item != null && !empty && item.getAddress() != null) {
                        StringBuilder tip = new StringBuilder();
                        if (StringUtils.isNotBlank(item.getName())) {
                            tip.append(item.getName()).append('\n');
                        }
                        tip.append(item.getAddress());
                        if (connectionHealth != null) {
                            ConnectionHealth.Status hs = connectionHealth.getStatus(item);
                            if (hs == ConnectionHealth.Status.REACHABLE) {
                                tip.append("\n\nStatus: reachable (")
                                   .append(connectionHealth.getStatusMessage(item)).append(')');
                            } else if (hs == ConnectionHealth.Status.UNREACHABLE) {
                                tip.append("\n\nStatus: unreachable (")
                                   .append(connectionHealth.getStatusMessage(item)).append(')');
                            }
                        }
                        if (StringUtils.isNotBlank(item.getNotes())) {
                            tip.append("\n\nNotes:\n").append(item.getNotes());
                        }
                        setTooltip(new Tooltip(tip.toString()));
                    } else {
                        setTooltip(null);
                    }
                }
            };

            cell.setOnMouseClicked(event -> {
                if (event.getClickCount() == 2 && !cell.isEmpty()) {
                    Connection conn = cell.getItem();
                    if (conn != null && conn.getAddress() != null) { // Only act on connections, not groups
                        if (launching.getAsBoolean()) {
                            return;
                        }
                        // Double-click launches the connection directly; use F2 to rename.
                        treeView.getSelectionModel().select(cell.getTreeItem());
                        listener.onLaunchSelected();
                    }
                }
            });
            return cell;
        });

        // Handle edit commit
        treeView.setOnEditCommit(event -> {
            Connection conn = event.getNewValue();
            if (conn != null && conn.getAddress() != null) {
                listener.onRenameCommitted(conn);
            }
        });

        // Build tree structure
        TreeItem<Connection> rootTree = new TreeItem<>(null);
        rootTree.setExpanded(true);
        treeView.setRoot(rootTree);
        treeView.setShowRoot(false);
        updateTreeView();

        // Rail footer: profile management actions.
        newButton = new Button("New");
        newButton.setOnAction(e -> listener.onNew());
        importButton = new Button("Import");
        importButton.setOnAction(e -> listener.onImport());
        exportButton = new Button("Export");
        exportButton.setOnAction(e -> listener.onExport());
        exportButton.setDisable(true);
        healthRefreshButton = new Button("Refresh status");
        healthRefreshButton.setTooltip(new Tooltip("Check now whether every configured server is reachable"));
        healthRefreshButton.setOnAction(e -> listener.onRefreshStatus());
        collectLogsButton = new Button("Collect logs");
        collectLogsButton.setTooltip(new Tooltip(
                "Save the launcher log, the client logs, the JVM crash files and the JVM options in one zip file"));
        collectLogsButton.setOnAction(e -> listener.onCollectLogs());

        // 2x2 grid plus a full-width row, so all actions fit the narrow rail without truncation.
        GridPane railFooter = new GridPane();
        railFooter.getStyleClass().add("rail-footer");
        railFooter.setHgap(8);
        railFooter.setVgap(8);
        ColumnConstraints colA = new ColumnConstraints();
        colA.setHgrow(Priority.ALWAYS);
        ColumnConstraints colB = new ColumnConstraints();
        colB.setHgrow(Priority.ALWAYS);
        railFooter.getColumnConstraints().addAll(colA, colB);
        railFooter.add(newButton, 0, 0);
        railFooter.add(importButton, 1, 0);
        railFooter.add(exportButton, 0, 1);
        railFooter.add(healthRefreshButton, 1, 1);
        railFooter.add(collectLogsButton, 0, 2, 2, 1);

        VBox.setVgrow(treeView, Priority.ALWAYS);
        root.getChildren().add(treeView);
        root.getChildren().add(railFooter);
    }

    public Node getRoot() {
        return root;
    }

    // ------------------------------------------------------------ tree model

    /** Rebuilds the tree from the current connections and filter text. */
    public void refresh() {
        updateTreeView();
    }

    private void updateTreeView() {
        updateTreeViewWithFilter(filterField != null ? filterField.getText() : "");
    }

    private void updateTreeViewWithFilter(String filter) {
        TreeItem<Connection> rootItem = treeView.getRoot();
        if (rootItem == null) {
            rootItem = new TreeItem<>(null);
            rootItem.setExpanded(true);
            treeView.setRoot(rootItem);
            treeView.setShowRoot(false);
        }
        rootItem.getChildren().clear();

        Map<String, TreeItem<Connection>> groupItems = new TreeMap<>();
        String filterLower = filter.toLowerCase(Locale.ROOT).trim();

        for (Connection conn : connections) {
            String groupName = StringUtils.isBlank(conn.getGroup()) ? "Ungrouped" : conn.getGroup();
            String name = conn.getName() != null ? conn.getName() : "";

            if (filterLower.isEmpty() || name.toLowerCase().contains(filterLower) || groupName.toLowerCase().contains(filterLower)) {
                TreeItem<Connection> groupItem = groupItems.computeIfAbsent(groupName,
                        k -> {
                            Connection groupConn = new Connection(null, "", null, null, null, null, null,
                                    null, false, false, null, false, null, false, null, null, groupName, null, false, false, null, false, null);
                            TreeItem<Connection> item = new TreeItem<>(groupConn);
                            item.setExpanded(true);
                            return item;
                        });

                TreeItem<Connection> connItem = new TreeItem<>(conn);
                groupItem.getChildren().add(connItem);

                if (!rootItem.getChildren().contains(groupItem)) {
                    rootItem.getChildren().add(groupItem);
                }
            }
        }
    }

    /** Sorts the connections tree by the given criterion. */
    private void updateTreeViewWithSort(String sortBy) {
        TreeItem<Connection> rootItem = treeView.getRoot();
        if (rootItem == null) return;
        rootItem.getChildren().clear();

        // Group then sort
        Map<String, List<Connection>> grouped = new TreeMap<>();
        for (Connection conn : connections) {
            String groupName = StringUtils.isBlank(conn.getGroup()) ? "Ungrouped" : conn.getGroup();
            grouped.computeIfAbsent(groupName, k -> new ArrayList<>()).add(conn);
        }

        for (List<Connection> conns : grouped.values()) {
            if ("Name".equals(sortBy)) {
                conns.sort(Comparator.comparing(c -> StringUtils.defaultString(c.getName())));
            } else if ("Last launched".equals(sortBy)) {
                conns.sort((a, b) -> Long.compare(b.getLastLaunchedMs(), a.getLastLaunchedMs()));
            } else if ("Added date".equals(sortBy)) {
                conns.sort(Comparator.comparing(Connection::getId));
            } else { // Group or default
                conns.sort(Comparator.comparing(c -> StringUtils.defaultString(c.getName())));
            }
        }

        // Now build the tree in sorted group order
        for (Map.Entry<String, List<Connection>> entry : grouped.entrySet()) {
            String groupName = entry.getKey();
            TreeItem<Connection> groupItem = new TreeItem<>(new Connection(null, "", null, null, null, null, null,
                    null, false, false, null, false, null, false, null, null, groupName, null, false, false, null, false, null));
            groupItem.setExpanded(true);
            for (Connection conn : entry.getValue()) {
                groupItem.getChildren().add(new TreeItem<>(conn));
            }
            rootItem.getChildren().add(groupItem);
        }
    }

    /** Finds the tree item that wraps the given connection instance. */
    public TreeItem<Connection> findItem(Connection conn) {
        TreeItem<Connection> rootItem = treeView.getRoot();
        if (rootItem == null) return null;
        for (TreeItem<Connection> groupItem : rootItem.getChildren()) {
            for (TreeItem<Connection> item : groupItem.getChildren()) {
                if (item.getValue() == conn) return item;
            }
        }
        return null;
    }

    // ----------------------------------------------------------- accessors

    public TreeView<Connection> getTree() {
        return treeView;
    }

    public SelectionModel<TreeItem<Connection>> getSelectionModel() {
        return treeView.getSelectionModel();
    }

    public TreeItem<Connection> getSelectedItem() {
        return treeView.getSelectionModel().getSelectedItem();
    }

    /** Selected connection, or null when a group (or nothing) is selected. */
    public Connection getSelectedConnection() {
        TreeItem<Connection> item = getSelectedItem();
        if (item == null || item.getValue() == null || item.getValue().getAddress() == null) {
            return null;
        }
        return item.getValue();
    }

    public void select(Connection conn) {
        TreeItem<Connection> item = findItem(conn);
        if (item != null) {
            getSelectionModel().select(item);
        }
    }

    public void select(TreeItem<Connection> item) {
        getSelectionModel().select(item);
    }

    public void clearSelection() {
        getSelectionModel().clearSelection();
    }

    public List<TreeItem<Connection>> getGroupItems() {
        TreeItem<Connection> rootItem = treeView.getRoot();
        return rootItem != null ? rootItem.getChildren() : new ArrayList<>();
    }

    public Button getNewButton() {
        return newButton;
    }

    /** Disables the rail actions and the tree while a launch is running. */
    public void setControlsEnabled(boolean enabled) {
        newButton.setDisable(!enabled);
        importButton.setDisable(!enabled);
        exportButton.setDisable(!enabled || connections.isEmpty());
        treeView.setDisable(!enabled);
    }

    /** Keeps Export disabled until there is at least one saved connection. */
    public void setExportDisabled(boolean disabled) {
        exportButton.setDisable(disabled);
    }
}
