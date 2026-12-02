package br.com.batepapo.client;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.layout.*;

import java.util.function.Consumer;

/** The channel confirmed by the socket determines which group's channel list is shown. */
final class GroupNavigation extends VBox {
    private final ListView<DirectAccess.Group> groups = new ListView<>();
    private final VBox rail = new VBox(8);
    private final Label groupName = new Label();
    private final MenuItem editPhoto = new MenuItem("Alterar ícone do grupo…");
    private ProfileAvatars avatars;
    private final MenuButton manage = new MenuButton("Configurações do grupo");
    private final MenuItem renameGroup = new MenuItem("Renomear grupo");
    private final MenuItem memberAction = new MenuItem("Adicionar pessoa");
    private final TextField entry = new TextField();
    private final Button submit = new Button();
    private final HBox form = new HBox(4, entry, submit);
    private final Label notice = new Label();
    private final Consumer<String> join;
    private final Runnable renderChannels;
    private DirectAccess access;
    private String username, channel;
    private boolean updating, online, posting;
    private enum Action { CREATE, MEMBER, RENAME_GROUP, RENAME_CHANNEL }
    private Action action;
    private int version;

    GroupNavigation(Consumer<String> join, Runnable renderChannels) {
        super(5);
        this.join = join;
        this.renderChannels = renderChannels;
        var heading = new Label("GRUPOS");
        heading.getStyleClass().add("rail-heading");
        heading.setLabelFor(groups);
        groups.setId("groups");
        groups.setAccessibleText("Escolher grupo");
        groups.setAccessibleHelp("Use as setas para mudar de grupo.");
        groups.setFixedCellSize(49);
        groups.setPlaceholder(new Region());
        groups.setMinWidth(0);
        groups.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(DirectAccess.Group group, boolean empty) {
                super.updateItem(group, empty);
                setText(null);
                setGraphic(empty || group == null || avatars == null ? null : avatars.groupIcon(group, 36));
                var tooltip = empty || group == null ? null : new Tooltip(group.name());
                if (tooltip != null) tooltip.setShowDelay(javafx.util.Duration.millis(200));
                setTooltip(tooltip);
                setAccessibleText(empty || group == null ? null : group.name());
            }
        });
        groups.getSelectionModel().selectedItemProperty().addListener((obs, old, chosen) -> {
            if (updating || !online) return;
            if (chosen != null && !chosen.channels().isEmpty() && !chosen.equals(current())) {
                hideForm();
                join.accept(chosen.channels().getFirst().id());
            }
        });
        rail.getStyleClass().add("group-rail");
        rail.setAlignment(Pos.TOP_CENTER);
        rail.setMinWidth(66);
        rail.setPrefWidth(66);
        rail.setMaxWidth(66);
        rail.getChildren().addAll(heading, groups);
        VBox.setVgrow(groups, Priority.ALWAYS);
        groupName.setId("selectedGroupName");
        groupName.setMinWidth(0);
        groupName.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(groupName, Priority.ALWAYS);
        manage.setId("manageGroups");
        manage.setMaxWidth(Double.MAX_VALUE);
        var newGroup = new MenuItem("Criar grupo");
        newGroup.setId("newGroup");
        newGroup.setOnAction(e -> showForm(Action.CREATE));
        memberAction.setId("newGroupMember");
        memberAction.setOnAction(e -> showForm(Action.MEMBER));
        renameGroup.setId("renameGroup");
        renameGroup.setOnAction(e -> showForm(Action.RENAME_GROUP));
        var reload = new MenuItem("Atualizar grupos");
        reload.setOnAction(e -> { notice.setText(""); refresh(); });
        editPhoto.setId("editGroupPhoto");
        editPhoto.setOnAction(e -> { if (avatars != null) avatars.showGroupEditor(current(), getScene().getWindow()); });
        manage.getItems().addAll(renameGroup, editPhoto, memberAction, newGroup, reload);
        entry.setId("groupEntry");
        entry.setMinWidth(0);
        HBox.setHgrow(entry, Priority.ALWAYS);
        entry.setOnAction(e -> submit.fire());
        submit.setId("submitGroup");
        submit.setOnAction(e -> submit());
        form.managedProperty().bind(form.visibleProperty());
        form.setVisible(false);
        notice.setId("groupNotice");
        notice.setWrapText(true);
        notice.getStyleClass().add("muted");
        notice.visibleProperty().bind(notice.textProperty().isNotEmpty());
        notice.managedProperty().bind(notice.visibleProperty());
        var row = new VBox(3, groupName, manage);
        row.setAlignment(Pos.CENTER_LEFT);
        getChildren().addAll(row, form, notice);
        updateControls();
    }

    VBox rail() { return rail; }

    void start(DirectAccess access, ProfileAvatars avatars, String username, String channel) {
        this.access = access;
        this.avatars = avatars;
        this.username = username;
        this.channel = channel;
        refresh();
    }

    void reset() {
        access = null;
        avatars = null;
        username = channel = null;
        ++version;
        posting = online = false;
        updating = true;
        try { groups.getItems().clear(); groups.getSelectionModel().clearSelection(); }
        finally { updating = false; }
        hideForm();
        updateControls();
    }

    void refresh() {
        if (access == null) return;
        int request = ++version;
        access.groups().whenComplete((rows, error) -> Platform.runLater(() -> {
            if (version != request) return;
            if (error != null) {
                notice.setText("Não foi possível carregar os grupos.");
                return;
            }
            updating = true;
            try { groups.getItems().setAll(rows); }
            finally { updating = false; }
            selectConfirmed();
            renderChannels.run();
        }));
    }

    void confirm(String channel) {
        if (!java.util.Objects.equals(this.channel, channel)) hideForm();
        this.channel = channel;
        selectConfirmed();
    }

    DirectAccess.Group current() {
        return groups.getItems().stream().filter(group -> group.channels().stream().anyMatch(c -> c.id().equals(channel)))
                .findFirst().orElse(null);
    }

    boolean isVoice(String id) {
        var group = current();
        return group != null && group.channels().stream().anyMatch(c -> c.id().equals(id) && c.voice());
    }

    String title(String id) {
        return groups.getItems().stream().flatMap(g -> g.channels().stream()).filter(c -> c.id().equals(id))
                .map(DirectAccess.Channel::name).findFirst().orElse("Canal");
    }

    boolean canCreateChannel() {
        var group = current();
        return group != null && group.owner().equalsIgnoreCase(username);
    }

    void setOnline(boolean online) {
        this.online = online;
        updateControls();
    }

    private void selectConfirmed() {
        updating = true;
        try {
            var selected = current();
            if (selected == null) groups.getSelectionModel().clearSelection();
            else groups.getSelectionModel().select(selected);
            groupName.setText(selected == null ? "Grupos" : selected.name());
            groupName.setTooltip(selected == null ? null : new Tooltip(selected.name()));
        }
        finally { updating = false; }
        updateControls();
    }

    private void updateControls() {
        groups.setDisable(!online || posting || groups.getItems().isEmpty());
        manage.setDisable(!online || posting || access == null);
        boolean owner = canCreateChannel();
        memberAction.setDisable(!owner || current().personal());
        editPhoto.setVisible(owner);
        renameGroup.setVisible(owner);
        form.setDisable(!online || posting);
    }

    void renameChannel() { if (canCreateChannel()) showForm(Action.RENAME_CHANNEL); }

    private void showForm(Action action) {
        this.action = action;
        entry.clear();
        entry.setPromptText(switch (action) {
            case CREATE, RENAME_GROUP -> "Nome do grupo";
            case RENAME_CHANNEL -> "Nome do canal";
            case MEMBER -> "@usuário";
        });
        if (action == Action.RENAME_GROUP) entry.setText(current().name());
        if (action == Action.RENAME_CHANNEL) entry.setText(title(channel));
        entry.setAccessibleText(entry.getPromptText());
        submit.setText(action == Action.CREATE ? "Criar" : action == Action.MEMBER ? "Adicionar" : "Salvar");
        notice.setText("");
        form.setVisible(true);
        entry.requestFocus();
        entry.selectAll();
    }

    private void hideForm() {
        notice.setText("");
        entry.clear();
        form.setVisible(false);
    }

    private void submit() {
        String value = entry.getText().strip();
        if (posting || !online || value.isEmpty()) return;
        var group = current();
        if (action != Action.CREATE && group == null) return;
        var origin = access;
        var submitted = action;
        String targetChannel = channel;
        posting = true;
        updateControls();
        var request = switch (submitted) {
            case CREATE -> origin.createGroup(value);
            case MEMBER -> origin.addMember(group.id(), value);
            case RENAME_GROUP -> origin.renameGroup(group.id(), value);
            case RENAME_CHANNEL -> origin.renameChannel(group.id(), targetChannel, value);
        };
        request.whenComplete((saved, error) -> Platform.runLater(() -> {
            if (access != origin) return;
            posting = false;
            updateControls();
            if (error != null) { notice.setText(reason(error)); return; }
            hideForm();
            if (submitted == Action.CREATE && online && saved instanceof DirectAccess.Group created) join.accept(created.channels().getFirst().id());
            else if (submitted == Action.MEMBER) notice.setText("Pessoa adicionada ao grupo.");
            refresh();
        }));
    }

    static String reason(Throwable error) {
        return error.getCause() != null ? error.getCause().getMessage() : error.getMessage();
    }
}
