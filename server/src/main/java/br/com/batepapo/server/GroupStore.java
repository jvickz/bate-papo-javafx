package br.com.batepapo.server;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.*;

/** Group metadata and membership share the account database and commit together. */
final class GroupStore {
    record Channel(String id, String name, String type) {}
    record Group(String id, String name, String owner, boolean personal, List<Channel> channels, List<String> members) {}
    static final class Denied extends RuntimeException {
        Denied() { super("Somente o dono do grupo pode fazer isso."); }
    }
    private final AccountStore accounts;

    GroupStore(AccountStore accounts) {
        this.accounts = accounts;
        try (var db = accounts.open(); var sql = db.createStatement()) {
            sql.executeUpdate("""
                CREATE TABLE IF NOT EXISTS wavecove.chat_groups (
                    id VARCHAR(24) PRIMARY KEY,
                    title VARCHAR(128) NOT NULL,
                    owner_key VARCHAR(24) NOT NULL REFERENCES wavecove.accounts(username_key),
                    personal_owner VARCHAR(24) UNIQUE REFERENCES wavecove.accounts(username_key)
                )
                """);
            sql.executeUpdate("ALTER TABLE wavecove.chat_groups ADD COLUMN IF NOT EXISTS avatar_png BYTEA");
            sql.executeUpdate("""
                CREATE TABLE IF NOT EXISTS wavecove.group_members (
                    group_id VARCHAR(24) NOT NULL REFERENCES wavecove.chat_groups(id),
                    member_key VARCHAR(24) NOT NULL REFERENCES wavecove.accounts(username_key),
                    PRIMARY KEY(group_id, member_key)
                )
                """);
            sql.executeUpdate("CREATE INDEX IF NOT EXISTS group_members_by_account ON wavecove.group_members(member_key, group_id)");
            sql.executeUpdate("""
                CREATE TABLE IF NOT EXISTS wavecove.group_channels (
                    id VARCHAR(24) PRIMARY KEY,
                    group_id VARCHAR(24) NOT NULL REFERENCES wavecove.chat_groups(id),
                    position_no INTEGER NOT NULL,
                    title VARCHAR(128) NOT NULL,
                    UNIQUE(group_id, position_no)
                )
                """);
            sql.executeUpdate("""
                ALTER TABLE wavecove.group_channels ADD COLUMN IF NOT EXISTS channel_type VARCHAR(5)
                DEFAULT 'text' NOT NULL CHECK (channel_type IN ('text','voice'))
                """);
        } catch (SQLException ex) {
            throw new IllegalArgumentException("Banco de grupos indisponível. Confira a conexão e as permissões.");
        }
    }

    private interface Work<T> { T run(Connection db) throws SQLException; }
    private <T> T transaction(Work<T> work) throws SQLException {
        try (var db = accounts.open()) {
            db.setAutoCommit(false);
            try {
                T result = work.run(db);
                db.commit();
                return result;
            } catch (RuntimeException | SQLException ex) {
                db.rollback();
                throw ex;
            }
        }
    }

    private static String key(String username) { return username.toLowerCase(Locale.ROOT); }
    private static String id() { return UUID.randomUUID().toString().replace("-", "").substring(0, 24); }
    static String title(String raw) {
        String value = raw == null ? "" : raw.strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > 48
                || value.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                    || Character.getType(c) == Character.LINE_SEPARATOR || Character.getType(c) == Character.PARAGRAPH_SEPARATOR))
            throw new IllegalArgumentException("Use um nome de 1 a 48 caracteres, sem quebras de linha.");
        return value;
    }

    private static PreparedStatement statement(Connection db, String query, String... params) throws SQLException {
        var sql = db.prepareStatement(query);
        for (int i = 0; i < params.length; i++) sql.setString(i + 1, params[i]);
        return sql;
    }

    private static void update(Connection db, String query, String... params) throws SQLException {
        try (var sql = statement(db, query, params)) { sql.executeUpdate(); }
    }

    private static void lockAccount(Connection db, String user) throws SQLException {
        try (var sql = statement(db, "SELECT username_key FROM wavecove.accounts WHERE username_key=? FOR UPDATE", user);
             var rows = sql.executeQuery()) {
            if (!rows.next()) throw new NoSuchElementException("Usuário não encontrado.");
        }
    }

    private static void ensurePersonal(Connection db, String user) throws SQLException {
        lockAccount(db, user);
        try (var sql = statement(db, "SELECT id FROM wavecove.chat_groups WHERE personal_owner=?", user);
             var rows = sql.executeQuery()) {
            if (rows.next()) return;
        }
        insertGroup(db, user, "Meu espaço", true);
    }

    private static String insertGroup(Connection db, String user, String name, boolean personal) throws SQLException {
        String group = id();
        update(db, "INSERT INTO wavecove.chat_groups(id,title,owner_key,personal_owner) VALUES(?,?,?,?)",
                group, name, user, personal ? user : null);
        update(db, "INSERT INTO wavecove.group_members(group_id,member_key) VALUES(?,?)", group, user);
        update(db, "INSERT INTO wavecove.group_channels(id,group_id,position_no,title) VALUES(?,?,0,?)",
                id(), group, "geral");
        return group;
    }

    private static final String VISIBLE = " FROM wavecove.group_members mine JOIN wavecove.chat_groups g ON g.id=mine.group_id ";

    byte[] avatar(String name, String group) throws SQLException {
        try (var db = accounts.open(); var sql = statement(db,
                "SELECT g.avatar_png" + VISIBLE + " WHERE mine.member_key=? AND g.id=?", key(name), group);
             var rows = sql.executeQuery()) {
            if (!rows.next()) throw new NoSuchElementException("Grupo indisponível.");
            return rows.getBytes(1);
        }
    }

    void requireAvatarOwner(String name, String group) throws SQLException {
        try (var db = accounts.open()) { ownedGroup(db, key(name), group, false); }
    }

    Group setAvatar(String name, String group, byte[] photo) throws SQLException {
        String user = key(name);
        return transaction(db -> {
            ownedGroup(db, user, group, true);
            try (var sql = db.prepareStatement("UPDATE wavecove.chat_groups SET avatar_png=? WHERE id=?")) {
                sql.setBytes(1, photo);
                sql.setString(2, group);
                sql.executeUpdate();
            }
            return readGroups(db, user, group).getFirst();
        });
    }

    List<Group> list(String name) throws SQLException {
        String user = key(name);
        return transaction(db -> {
            ensurePersonal(db, user);
            return readGroups(db, user, null);
        });
    }

    private static List<Group> readGroups(Connection db, String user, String group) throws SQLException {
        String condition = " WHERE mine.member_key=?" + (group == null ? "" : " AND g.id=?");
        String[] params = group == null ? new String[]{user} : new String[]{user, group};
        var groups = new LinkedHashMap<String, Group>();
        // Read titles, channels and members in one statement so concurrent edits share one snapshot.
        String entries = """
                JOIN (
                    SELECT group_id,0 AS kind,position_no,id AS detail_id,title AS detail_name,channel_type
                    FROM wavecove.group_channels
                    UNION ALL
                    SELECT gm.group_id,1,0,gm.member_key,member_account.display_name,NULL
                    FROM wavecove.group_members gm
                    JOIN wavecove.accounts member_account ON gm.member_key=member_account.username_key
                ) detail ON detail.group_id=g.id
                """;
        try (var sql = statement(db, "SELECT g.id,g.title,a.display_name,g.personal_owner,detail.kind,detail.detail_id,detail.detail_name,detail.channel_type"
                + VISIBLE + " JOIN wavecove.accounts a ON a.username_key=g.owner_key " + entries + condition
                + " ORDER BY CASE WHEN g.personal_owner IS NULL THEN 1 ELSE 0 END,g.title,g.id,detail.kind,detail.position_no,detail.detail_id", params);
             var rows = sql.executeQuery()) {
            while (rows.next()) {
                String groupId = rows.getString(1);
                var result = groups.get(groupId);
                if (result == null) {
                    result = new Group(groupId, rows.getString(2), rows.getString(3), rows.getString(4) != null,
                            new ArrayList<>(), new ArrayList<>());
                    groups.put(groupId, result);
                }
                if (rows.getInt(5) == 0) result.channels().add(new Channel(rows.getString(6), rows.getString(7), rows.getString(8)));
                else result.members().add(rows.getString(7));
            }
        }
        return List.copyOf(groups.values());
    }

    Map<String, String> channelTypes(String name) throws SQLException {
        String user = key(name);
        return transaction(db -> {
            ensurePersonal(db, user);
            try (var sql = statement(db, "SELECT c.id,c.channel_type" + VISIBLE + " JOIN wavecove.group_channels c ON c.group_id=g.id"
                    + " WHERE mine.member_key=? ORDER BY CASE WHEN g.personal_owner IS NULL THEN 1 ELSE 0 END,g.id,c.position_no", user);
                 var rows = sql.executeQuery()) {
                var types = new LinkedHashMap<String, String>();
                while (rows.next()) types.put(rows.getString(1), rows.getString(2));
                return types;
            }
        });
    }

    Set<String> groupMembers(String name, String group) throws SQLException {
        try (var db = accounts.open(); var sql = statement(db, """
                SELECT a.display_name FROM wavecove.group_members mine
                JOIN wavecove.group_members m ON m.group_id=mine.group_id
                JOIN wavecove.accounts a ON a.username_key=m.member_key
                WHERE mine.member_key=? AND mine.group_id=?
                """, key(name), group); var rows = sql.executeQuery()) {
            var members = new HashSet<String>();
            while (rows.next()) members.add(rows.getString(1));
            if (members.isEmpty()) throw new NoSuchElementException("Grupo indisponível.");
            return members;
        }
    }

    // 20 groups with 20 channels fit together in the bounded websocket catalog.
    private static void checkGroupLimit(Connection db, String user) throws SQLException {
        try (var sql = statement(db, "SELECT COUNT(*) FROM wavecove.group_members WHERE member_key=?", user);
             var rows = sql.executeQuery()) {
            rows.next();
            if (rows.getInt(1) >= 20) throw new IllegalStateException("Cada conta pode participar de até 20 grupos.");
        }
    }

    Group create(String name, String rawTitle) throws SQLException {
        String user = key(name), groupTitle = title(rawTitle);
        return transaction(db -> {
            ensurePersonal(db, user);
            checkGroupLimit(db, user);
            String group = insertGroup(db, user, groupTitle, false);
            return readGroups(db, user, group).getFirst();
        });
    }

    Group renameGroup(String name, String group, String rawTitle) throws SQLException {
        String user = key(name), groupTitle = title(rawTitle);
        return transaction(db -> {
            ownedGroup(db, user, group, true);
            update(db, "UPDATE wavecove.chat_groups SET title=? WHERE id=?", groupTitle, group);
            return readGroups(db, user, group).getFirst();
        });
    }

    Group renameChannel(String name, String group, String channel, String rawTitle) throws SQLException {
        String user = key(name), channelTitle = title(rawTitle);
        return transaction(db -> {
            ownedGroup(db, user, group, true);
            try (var sql = statement(db, "UPDATE wavecove.group_channels SET title=? WHERE group_id=? AND id=?", channelTitle, group, channel)) {
                if (sql.executeUpdate() != 1) throw new NoSuchElementException("Canal indisponível.");
            }
            checkChannelName(db, group, channel, channelTitle);
            return readGroups(db, user, group).getFirst();
        });
    }

    private static int checkChannelName(Connection db, String group, String exceptId, String title) throws SQLException {
        int count = 0;
        try (var sql = statement(db, "SELECT id,title FROM wavecove.group_channels WHERE group_id=?", group);
             var rows = sql.executeQuery()) {
            while (rows.next()) {
                if (!rows.getString(1).equals(exceptId) && title.equalsIgnoreCase(rows.getString(2)))
                    throw new IllegalStateException("Este nome de canal já existe no grupo.");
                count++;
            }
        }
        return count;
    }

    private static boolean ownedGroup(Connection db, String user, String group, boolean lock) throws SQLException {
        String query = "SELECT owner_key,personal_owner FROM wavecove.chat_groups WHERE id=?";
        try (var sql = statement(db, lock ? query + " FOR UPDATE" : query, group);
             var rows = sql.executeQuery()) {
            if (!rows.next()) throw new NoSuchElementException("Grupo indisponível.");
            if (!user.equals(rows.getString(1))) {
                if (!isMember(db, group, user)) throw new NoSuchElementException("Grupo indisponível.");
                throw new Denied();
            }
            return rows.getString(2) != null;
        }
    }

    private static boolean isMember(Connection db, String group, String user) throws SQLException {
        try (var sql = statement(db, "SELECT 1 FROM wavecove.group_members WHERE group_id=? AND member_key=?", group, user);
             var rows = sql.executeQuery()) { return rows.next(); }
    }

    Group addMember(String name, String group, String rawPeer) throws SQLException {
        String user = key(name);
        String peer = rawPeer == null ? "" : rawPeer.strip().replaceFirst("^@", "");
        if (!peer.matches("[A-Za-z0-9_]{3,24}")) throw new IllegalArgumentException("Informe o @usuário cadastrado.");
        String recipient = key(peer);
        return transaction(db -> {
            if (ownedGroup(db, user, group, true)) throw new IllegalStateException("Seu espaço pessoal é exclusivo. Crie um grupo para convidar pessoas.");
            if (!isMember(db, group, recipient)) {
                ensurePersonal(db, recipient);
                checkGroupLimit(db, recipient);
                update(db, "INSERT INTO wavecove.group_members(group_id,member_key) VALUES(?,?)", group, recipient);
            }
            return readGroups(db, user, group).getFirst();
        });
    }

    Group addChannel(String name, String group, String rawTitle, String type) throws SQLException {
        String user = key(name), channelTitle = title(rawTitle);
        if (!"text".equals(type) && !"voice".equals(type))
            throw new IllegalArgumentException("Escolha um canal de texto ou voz.");
        return transaction(db -> {
            ownedGroup(db, user, group, true);
            int position = checkChannelName(db, group, null, channelTitle);
            if (position >= 20) throw new IllegalStateException("O grupo atingiu o limite de 20 canais.");
            try (var sql = db.prepareStatement("INSERT INTO wavecove.group_channels(id,group_id,position_no,title,channel_type) VALUES(?,?,?,?,?)")) {
                sql.setString(1, id());
                sql.setString(2, group);
                sql.setInt(3, position);
                sql.setString(4, channelTitle);
                sql.setString(5, type);
                sql.executeUpdate();
            }
            return readGroups(db, user, group).getFirst();
        });
    }
}
