// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.remote.lanes;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Finds a folder of home by a part of its name or its path. */
final class FolderSearch {

    /** How deep under home; a deeper one is reached by browsing. */
    private static final int DEPTH = 6;
    private static final int FOUND = 30;
    private static final long KEPT = 60_000;
    /** What a build or a package manager fills; hidden folders are passed over too. */
    private static final Set<String> PASSED = Set.of("node_modules", "target", "build", "dist", "out", "venv", "__pycache__");

    /** @param project whether it is a git repository */
    private record Folder(String path, String name, int depth, boolean project) {
    }

    private final Path home;
    private List<Folder> folders = List.of();
    private long readAt;

    FolderSearch(Path home) {
        this.home = home;
    }

    /** The folders whose path has every word: first those whose own name fits the last word best. */
    List<String> find(String asked) throws IOException {
        List<String> words = Arrays.stream(asked.toLowerCase(Locale.ROOT).split("[\\s/]+")).filter(w -> !w.isEmpty()).toList();
        if (words.isEmpty()) return List.of();
        return folders().stream().filter(f -> words.stream().allMatch(f.path().toLowerCase(Locale.ROOT)::contains))
                .sorted(Comparator.comparingInt((Folder f) -> fit(f.name().toLowerCase(Locale.ROOT), words.getLast()))
                        .thenComparing(Folder::project, Comparator.reverseOrder()).thenComparingInt(Folder::depth)
                        .thenComparing(Folder::path))
                .limit(FOUND).map(f -> home.resolve(f.path()).toString()).toList();
    }

    private static int fit(String name, String word) {
        if (name.equals(word)) return 0;
        if (name.startsWith(word)) return 1;
        return name.contains(word) ? 2 : 3;
    }

    private synchronized List<Folder> folders() throws IOException {
        if (System.currentTimeMillis() - readAt < KEPT) return folders;
        List<Folder> found = new ArrayList<>();
        Files.walkFileTree(home, Set.of(), DEPTH, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                return dir.equals(home) || add(dir) ? FileVisitResult.CONTINUE : FileVisitResult.SKIP_SUBTREE;
            }

            /** A folder at the last depth comes here, unopened. */
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                if (attributes.isDirectory()) add(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException e) {
                return FileVisitResult.CONTINUE;   // not readable: nothing to start there
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) {
                return FileVisitResult.CONTINUE;
            }

            private boolean add(Path dir) {
                String name = dir.getFileName().toString();
                if (name.startsWith(".") || PASSED.contains(name)) return false;
                Path path = home.relativize(dir);
                found.add(new Folder(path.toString(), name, path.getNameCount(), Files.exists(dir.resolve(".git"))));
                return true;
            }
        });
        folders = List.copyOf(found);
        readAt = System.currentTimeMillis();
        return folders;
    }
}
