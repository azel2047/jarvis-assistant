package com.jarvis.computer;

import com.jarvis.security.PermissionManager;
import com.jarvis.util.OSDetector;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Provides verified cross-platform file management: search, browse, metadata, folder creation,
 * move/rename, copy, document reading, directory organization, and HIGH-risk confirmation-gated deletion.
 */
public class FileManagementService {

    private static final Set<String> READABLE_EXTENSIONS = Set.of(
            "txt", "md", "json", "xml", "yaml", "yml", "properties", "csv", "log",
            "java", "py", "js", "ts", "sql", "sh", "html", "css"
    );

    private static final Map<String, String> ORGANIZATION_BUCKETS = Map.ofEntries(
            Map.entry("pdf", "Documents"),
            Map.entry("doc", "Documents"),
            Map.entry("docx", "Documents"),
            Map.entry("txt", "Documents"),
            Map.entry("md", "Documents"),
            Map.entry("csv", "Data"),
            Map.entry("json", "Data"),
            Map.entry("png", "Images"),
            Map.entry("jpg", "Images"),
            Map.entry("jpeg", "Images"),
            Map.entry("svg", "Images"),
            Map.entry("zip", "Archives"),
            Map.entry("tar", "Archives"),
            Map.entry("gz", "Archives")
    );

    public record FileMetadata(String name, Path path, boolean directory, long sizeBytes, Instant lastModified) {
    }

    public record FileOperationOutcome(boolean success, String message, Path targetPath) {
    }

    private final PermissionManager permissionManager;

    public FileManagementService(PermissionManager permissionManager) {
        this.permissionManager = permissionManager;
    }

    public List<FileMetadata> searchFiles(Path rootDir, String nameQuery, int maxDepth, int maxResults, String actor) {
        Path expanded = Path.of(OSDetector.expandUserPath(rootDir.toString()));
        var decision = permissionManager.authorize(
                "search_files",
                "Search files matching '" + nameQuery + "' under " + expanded,
                "{\"root\":\"" + expanded + "\",\"query\":\"" + nameQuery + "\"}",
                actor
        );
        if (!decision.permitted() || !Files.exists(expanded)) {
            return List.of();
        }
        String q = nameQuery == null ? "" : nameQuery.trim().toLowerCase(Locale.ROOT);
        List<FileMetadata> results = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(expanded, Math.max(1, maxDepth))) {
            walk.filter(p -> p.getFileName() != null && p.getFileName().toString().toLowerCase(Locale.ROOT).contains(q))
                    .limit(Math.max(1, maxResults))
                    .forEach(p -> results.add(inspectMetadata(p)));
        } catch (IOException ignored) {
        }
        return results;
    }

    public List<FileMetadata> browseDirectory(Path directory) throws IOException {
        Path expanded = Path.of(OSDetector.expandUserPath(directory.toString()));
        if (!Files.isDirectory(expanded)) {
            throw new IOException("Not a valid directory: " + expanded);
        }
        List<FileMetadata> entries = new ArrayList<>();
        try (Stream<Path> list = Files.list(expanded)) {
            list.sorted().forEach(p -> entries.add(inspectMetadata(p)));
        }
        return entries;
    }

    public FileMetadata inspectMetadata(Path path) {
        try {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class);
            return new FileMetadata(
                    path.getFileName() != null ? path.getFileName().toString() : path.toString(),
                    path.toAbsolutePath(),
                    attrs.isDirectory(),
                    attrs.size(),
                    attrs.lastModifiedTime().toInstant()
            );
        } catch (IOException e) {
            return new FileMetadata(
                    path.getFileName() != null ? path.getFileName().toString() : path.toString(),
                    path.toAbsolutePath(),
                    Files.isDirectory(path),
                    0L,
                    Instant.EPOCH
            );
        }
    }

    public FileOperationOutcome createFolder(Path dirPath, String actor) {
        Path target = Path.of(OSDetector.expandUserPath(dirPath.toString())).toAbsolutePath();
        var decision = permissionManager.authorize(
                "create_folder",
                "Create directory " + target,
                "{\"path\":\"" + target + "\"}",
                actor
        );
        if (!decision.permitted()) {
            return new FileOperationOutcome(false, decision.reason(), target);
        }
        try {
            Files.createDirectories(target);
            boolean verified = Files.isDirectory(target);
            return new FileOperationOutcome(verified,
                    verified ? "Verified directory exists: " + target : "Directory creation could not be verified: " + target,
                    target);
        } catch (IOException e) {
            return new FileOperationOutcome(false, "Failed to create directory: " + e.getMessage(), target);
        }
    }

    public FileOperationOutcome copyFile(Path source, Path destination, String actor) {
        Path src = Path.of(OSDetector.expandUserPath(source.toString())).toAbsolutePath();
        Path dst = Path.of(OSDetector.expandUserPath(destination.toString())).toAbsolutePath();
        var decision = permissionManager.authorize(
                "copy_file",
                "Copy " + src + " -> " + dst,
                "{\"source\":\"" + src + "\",\"destination\":\"" + dst + "\"}",
                actor
        );
        if (!decision.permitted()) {
            return new FileOperationOutcome(false, decision.reason(), dst);
        }
        try {
            if (dst.getParent() != null) {
                Files.createDirectories(dst.getParent());
            }
            Files.copy(src, dst, StandardCopyOption.REPLACE_EXISTING);
            boolean verified = Files.exists(dst) && Files.size(dst) == Files.size(src);
            return new FileOperationOutcome(verified, "Copied and verified file at " + dst, dst);
        } catch (IOException e) {
            return new FileOperationOutcome(false, "Copy failed: " + e.getMessage(), dst);
        }
    }

    public FileOperationOutcome moveOrRenameFile(Path source, Path destination, String actor) {
        Path src = Path.of(OSDetector.expandUserPath(source.toString())).toAbsolutePath();
        Path dst = Path.of(OSDetector.expandUserPath(destination.toString())).toAbsolutePath();
        var decision = permissionManager.authorize(
                "move_or_rename_file",
                "Move/rename " + src + " -> " + dst,
                "{\"source\":\"" + src + "\",\"destination\":\"" + dst + "\"}",
                actor
        );
        if (!decision.permitted()) {
            return new FileOperationOutcome(false, decision.reason(), dst);
        }
        try {
            if (dst.getParent() != null) {
                Files.createDirectories(dst.getParent());
            }
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
            boolean verified = Files.exists(dst) && !Files.exists(src);
            return new FileOperationOutcome(verified, "Moved and verified file at " + dst, dst);
        } catch (IOException e) {
            return new FileOperationOutcome(false, "Move failed: " + e.getMessage(), dst);
        }
    }

    public FileOperationOutcome deleteFile(Path targetPath, String actor) {
        Path target = Path.of(OSDetector.expandUserPath(targetPath.toString())).toAbsolutePath();
        // Destructive operation ALWAYS goes through HIGH-risk delete_file authorization!
        var decision = permissionManager.authorize(
                "delete_file",
                "Permanently delete " + target,
                "{\"path\":\"" + target + "\"}",
                actor
        );
        if (!decision.permitted()) {
            return new FileOperationOutcome(false, decision.reason(), target);
        }
        try {
            boolean existed = Files.deleteIfExists(target);
            boolean gone = !Files.exists(target);
            return new FileOperationOutcome(existed && gone,
                    existed && gone ? "Deleted and verified removal of " + target : "Target did not exist: " + target,
                    target);
        } catch (IOException e) {
            return new FileOperationOutcome(false, "Delete failed: " + e.getMessage(), target);
        }
    }

    public String readDocument(Path filePath, int maxChars, String actor) throws IOException {
        Path target = Path.of(OSDetector.expandUserPath(filePath.toString())).toAbsolutePath();
        var decision = permissionManager.authorize(
                "read_file",
                "Read document " + target,
                "{\"path\":\"" + target + "\"}",
                actor
        );
        if (!decision.permitted()) {
            throw new SecurityException(decision.reason());
        }
        if (!Files.isRegularFile(target)) {
            throw new IOException("File does not exist: " + target);
        }
        String fileName = target.getFileName().toString();
        String ext = fileName.contains(".") ? fileName.substring(fileName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT) : "";
        if (!ext.isEmpty() && !READABLE_EXTENSIONS.contains(ext) && Files.size(target) > 512_000) {
            throw new IOException("Unsupported binary document type (." + ext + ") for plain text reader");
        }
        String text = Files.readString(target, StandardCharsets.UTF_8);
        return text.length() <= maxChars ? text : text.substring(0, maxChars) + "\n...[truncated]";
    }

    public FileOperationOutcome organizeDirectoryByExtension(Path directory, String actor) {
        Path dir = Path.of(OSDetector.expandUserPath(directory.toString())).toAbsolutePath();
        var decision = permissionManager.authorize(
                "move_or_rename_file",
                "Organize files by extension inside " + dir,
                "{\"directory\":\"" + dir + "\"}",
                actor
        );
        if (!decision.permitted()) {
            return new FileOperationOutcome(false, decision.reason(), dir);
        }
        if (!Files.isDirectory(dir)) {
            return new FileOperationOutcome(false, "Not a directory: " + dir, dir);
        }
        int movedCount = 0;
        try (Stream<Path> files = Files.list(dir)) {
            for (Path file : files.toList()) {
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                String name = file.getFileName().toString();
                int dot = name.lastIndexOf('.');
                if (dot <= 0) {
                    continue;
                }
                String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
                String bucket = ORGANIZATION_BUCKETS.get(ext);
                if (bucket != null) {
                    Path subDir = dir.resolve(bucket);
                    Files.createDirectories(subDir);
                    Files.move(file, subDir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                    movedCount++;
                }
            }
            return new FileOperationOutcome(true, "Organized " + movedCount + " files into category folders in " + dir, dir);
        } catch (IOException e) {
            return new FileOperationOutcome(false, "Organization failed: " + e.getMessage(), dir);
        }
    }
}
