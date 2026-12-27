package com.jarvis.service;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jarvis.model.Conversation;
import com.jarvis.model.Message;
import com.jarvis.util.JsonUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

final class ConversationJournal {
    enum Kind { CREATE, MESSAGE, DELETE, METADATA }

    record Operation(UUID id, Kind kind, long conversationId, Conversation conversation,
                     Message message, String title, String summary) {}

    static final class State {
        public int version = 1;
        public long nextId = -1;
        public Map<Long, Conversation> conversations = new HashMap<>();
        public Map<Long, List<Message>> messages = new HashMap<>();
        public Map<Long, Long> aliases = new HashMap<>();
        public Set<Long> deleted = new HashSet<>();
        public List<Operation> pending = new ArrayList<>();

        long allocateId() {
            if (nextId == Long.MIN_VALUE) throw new IllegalStateException("Conversation IDs exhausted");
            return nextId--;
        }
    }

    private static final Map<Path, Object> LOCKS = new ConcurrentHashMap<>();
    private static final ObjectMapper JSON = JsonUtil.mapper().copy()
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final Path directory;
    private final Path file;
    private final Path lockFile;
    private final Object monitor;

    ConversationJournal(Path directory) {
        this.directory = directory.toAbsolutePath().normalize();
        this.file = this.directory.resolve("journal.json");
        this.lockFile = this.directory.resolve("journal.lock");
        this.monitor = LOCKS.computeIfAbsent(this.directory, ignored -> new Object());
    }

    <T> T locked(Function<State, T> action) {
        synchronized (monitor) {
            try {
                createPrivateDirectory(directory);
                rejectLink(lockFile);
                try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE,
                        StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                    restrict(lockFile, false);
                    try (FileLock ignored = channel.lock()) {
                        return action.apply(load());
                    }
                }
            } catch (IOException e) {
                throw new IllegalStateException("Penyimpanan percakapan lokal tidak dapat dibaca atau ditulis", e);
            }
        }
    }

    private State load() throws IOException {
        rejectLink(file);
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return new State();
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Journal is not a file");
        restrict(file, false);
        var tree = JSON.readTree(Files.readAllBytes(file));
        for (String field : List.of("version", "nextId", "conversations", "messages", "aliases", "deleted", "pending")) {
            if (tree == null || !tree.hasNonNull(field)) throw new IOException("Incomplete conversation journal");
        }
        State state = JSON.treeToValue(tree, State.class);
        validate(state);
        return state;
    }

    void save(State state) {
        Path temporary = null;
        try {
            validate(state);
            rejectLink(file);
            temporary = Files.createTempFile(directory, ".journal-", ".tmp");
            restrict(temporary, false);
            byte[] bytes = JSON.writeValueAsBytes(state);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            // Windows cannot open directories as channels; POSIX also flushes the rename before acknowledging it.
            if (Files.getFileAttributeView(directory, PosixFileAttributeView.class) != null) {
                try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
                    channel.force(true);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Percakapan belum tersimpan: penulisan journal lokal gagal", e);
        } finally {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
            }
        }
    }

    private static void validate(State state) throws IOException {
        if (state == null || state.version != 1 || state.nextId >= 0 || state.conversations == null
                || state.messages == null || state.aliases == null || state.deleted == null || state.pending == null) {
            throw new IOException("Invalid conversation journal");
        }
        Set<UUID> operations = new HashSet<>();
        for (var entry : state.conversations.entrySet()) {
            Conversation c = entry.getValue();
            if (c == null || entry.getKey() == null || c.id() != entry.getKey() || c.id() == 0
                    || c.userId() <= 0 || c.title() == null || c.aiMode() == null
                    || c.createdAt() == null || c.updatedAt() == null) throw new IOException("Invalid conversation");
            checkId(state, c.id());
        }
        for (var entry : state.messages.entrySet()) {
            if (entry.getKey() == null || entry.getKey() == 0 || entry.getValue() == null) throw new IOException("Invalid messages");
            Set<Long> ids = new HashSet<>();
            for (Message m : entry.getValue()) {
                validateMessage(state, m, entry.getKey());
                if (!ids.add(m.id())) throw new IOException("Duplicate message ID");
            }
        }
        for (var entry : state.aliases.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getKey() >= 0 || entry.getValue() <= 0) {
                throw new IOException("Invalid conversation alias");
            }
            checkId(state, entry.getKey());
        }
        for (Long id : state.deleted) {
            if (id == null || id == 0) throw new IOException("Invalid deletion tombstone");
            checkId(state, id);
        }
        for (Operation operation : state.pending) {
            if (operation == null || operation.id() == null || operation.kind() == null
                    || operation.conversationId() == 0 || !operations.add(operation.id())) throw new IOException("Invalid operation");
            checkId(state, operation.conversationId());
            if (operation.kind() == Kind.CREATE) {
                Conversation c = operation.conversation();
                if (c == null || c.id() != operation.conversationId() || c.id() >= 0 || c.userId() <= 0
                        || c.title() == null || c.aiMode() == null || c.createdAt() == null || c.updatedAt() == null) {
                    throw new IOException("Invalid create operation");
                }
            }
            if (operation.kind() == Kind.MESSAGE) validateMessage(state, operation.message(), operation.conversationId());
            if (operation.kind() == Kind.DELETE && !state.deleted.contains(operation.conversationId())) {
                throw new IOException("Missing deletion tombstone");
            }
            if (operation.kind() == Kind.METADATA && operation.title() == null && operation.summary() == null) {
                throw new IOException("Invalid metadata operation");
            }
        }
    }

    private static void validateMessage(State state, Message message, long conversationId) throws IOException {
        if (message == null || message.id() == 0 || message.conversationId() != conversationId || message.content() == null
                || message.role() == null || !Set.of("SYSTEM", "USER", "ASSISTANT", "TOOL").contains(message.role())
                || message.createdAt() == null || message.latencyMs() < 0
                || (message.toolStatus() != null && !Set.of("PENDING", "SUCCESS", "FAILED", "REJECTED").contains(message.toolStatus()))) {
            throw new IOException("Invalid message");
        }
        checkId(state, message.id());
    }

    private static void checkId(State state, long id) throws IOException {
        if (id < 0 && id <= state.nextId) throw new IOException("Invalid journal sequence");
    }

    private static void createPrivateDirectory(Path directory) throws IOException {
        if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            rejectLink(directory);
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Journal directory is not a directory");
            restrict(directory, true);
            return;
        }
        Path parent = directory.getParent();
        if (parent == null) throw new IOException("Missing journal parent");
        if (!Files.exists(parent)) createPrivateDirectory(parent);
        if (Files.getFileAttributeView(parent, PosixFileAttributeView.class) != null) {
            Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else {
            Files.createDirectory(directory);
        }
        restrict(directory, true);
    }

    private static void rejectLink(Path path) throws IOException {
        if (Files.isSymbolicLink(path)) throw new IOException("Symbolic links are not allowed for the conversation journal");
    }

    private static void restrict(Path path, boolean directory) throws IOException {
        PosixFileAttributeView posix = Files.getFileAttributeView(path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (posix != null) {
            posix.setPermissions(PosixFilePermissions.fromString(directory ? "rwx------" : "rw-------"));
            return;
        }
        AclFileAttributeView acl = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (acl == null) throw new IOException("Filesystem cannot protect private conversations");
        acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build()));
    }
}
