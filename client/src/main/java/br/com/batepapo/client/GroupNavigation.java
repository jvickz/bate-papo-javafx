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
    private final MenuButton manage = new MenuButton("+");
    private final MenuItem memberAction = new MenuItem("Adicionar pessoa");
    private final TextField entry = new TextField();
    private final Button submit = new Button();
    private final HBox form = new HBox(4, entry, submit);
    private final Label notice = new Label();
    private final Consumer<String> join;
    private final Runnable renderChannels;
    private DirectAccess access;
    private String username, channel;
    private boolean updating, online, posting, creating;
    private int version;

    GroupNavigation(Consumer<String> join, Runnable renderChannels, Runnable showMembers) {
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
                setTooltip(empty || group == null ? null : new Tooltip(group.name()));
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
        manage.setAccessibleText("Gerenciar grupos");
        var newGroup = new MenuItem("Criar grupo");
        newGroup.setId("newGroup");
        newGroup.setOnAction(e -> showForm(true));
        memberAction.setId("newGroupMember");
        memberAction.setOnAction(e -> showForm(false));
        var members = new MenuItem("Ver membros");
        members.setOnAction(e -> { hideForm(); showMembers.run(); });
        var reload = new MenuItem("Atualizar grupos");
        reload.setOnAction(e -> { notice.setText(""); refresh(); });
        editPhoto.setId("editGroupPhoto");
        editPhoto.setOnAction(e -> { if (avatars != null) avatars.showGroupEditor(current(), getScene().getWindow()); });
        manage.getItems().addAll(newGroup, memberAction, members, editPhoto, reload);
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
        var row = new HBox(5, groupName, manage);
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
        form.setDisable(!online || posting);
    }

    private void showForm(boolean creating) {
        this.creating = creating;
        entry.clear();
        entry.setPromptText(creating ? "Nome do grupo" : "@usuário");
        entry.setAccessibleText(entry.getPromptText());
        submit.setText(creating ? "Criar" : "Adicionar");
        notice.setText("");
        form.setVisible(true);
        entry.requestFocus();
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
        if (!creating && group == null) return;
        var origin = access;
        boolean newGroup = creating;
        posting = true;
        updateControls();
        var request = newGroup ? origin.createGroup(value) : origin.addMember(group.id(), value);
        request.whenComplete((saved, error) -> Platform.runLater(() -> {
            if (access != origin) return;
            posting = false;
            updateControls();
            if (error != null) { notice.setText(reason(error)); return; }
            hideForm();
            if (newGroup && online) join.accept(saved.channels().getFirst().id());
            else notice.setText("Pessoa adicionada ao grupo.");
            refresh();
        }));
    }

    static String reason(Throwable error) {
        return error.getCause() != null ? error.getCause().getMessage() : error.getMessage();
    }
}
