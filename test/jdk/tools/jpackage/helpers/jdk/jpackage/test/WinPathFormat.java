/*
 * Copyright (c) 2027, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.
 *
 * This code is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
 * version 2 for more details (a copy is included in the LICENSE file that
 * accompanied this code).
 *
 * You should have received a copy of the GNU General Public License version
 * 2 along with this work; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
 *
 * Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
 * or visit www.oracle.com if you need additional information or have any
 * questions.
 */
package jdk.jpackage.test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Extended forms of paths on Windows.
 */
public enum WinPathFormat {

    /**
     * {@code \\?\}
     */
    EXTENDED_DRIVE {
        @Override
        public String apply(Path v, Optional<Function<String, RuntimeException>> exceptionCtor) {
            checkStartsWithDrive(v);
            return "\\\\?\\" + v;
        }
    },

    /**
     * {@code \\.\}
     */
    DEVICE_DRIVE {
        @Override
        public String apply(Path v, Optional<Function<String, RuntimeException>> exceptionCtor) {
            checkStartsWithDrive(v);
            return "\\\\.\\" + v;
        }
    },

    /**
     * {@code \\server\share\}
     */
    UNC {
        @Override
        public String apply(Path v, Optional<Function<String, RuntimeException>> exceptionCtor) {
            return uncPath(v, exceptionCtor);
        }
    },

    /**
     * {@code \\?\UNC\\server\share\}
     */
    EXTENDED_UNC {
        @Override
        public String apply(Path v, Optional<Function<String, RuntimeException>> exceptionCtor) {
            return "\\\\?\\UNC\\" + uncPath(v, exceptionCtor).substring(2);
        }
    },

    /**
     * {@code \\.\UNC\\server\share\}
     */
    DOS_EXTENDED_UNC {
        @Override
        public String apply(Path v, Optional<Function<String, RuntimeException>> exceptionCtor) {
            return "\\\\.\\" + EXTENDED_UNC.apply(v, exceptionCtor).substring("\\\\?\\".length());
        }
    },

    /**
     * {@code \\?\Volume{$GUID}\}
     */
    VOLUME_GUID {
        @Override
        public String apply(Path v, Optional<Function<String, RuntimeException>> exceptionCtor) {
            checkStartsWithDrive(v);

            var root = v.getRoot();

            var exec = Executor.of("mountvol.exe", root.toString(), "/L").saveOutput().dumpOutput();
            var output = exceptionCtor.map(ec -> {
                var result = exec.executeWithoutExitCodeCheck();
                if (result.getExitCode() != 0) {
                    throw ec.apply("Cannot query the volume name for [%s]".formatted(root));
                }
                return result;
            }).orElseGet(exec::execute).getOutput();

            var pattern = Pattern.compile(Pattern.quote("\\\\?\\Volume{") + "[0-9a-fA-F-]+" + Pattern.quote("}\\"));

            var volume = output.stream().map(String::strip)
                    .filter(pattern.asMatchPredicate())
                    .findFirst().orElseThrow(() -> {
                        return exceptionCtor.orElse(RuntimeException::new)
                                .apply("Volume name unavailable for [%s]".formatted(root));
                    });

            return volume + root.relativize(v);
        }
    },

    /**
     * {@code \\.\Volume{$GUID}\}
     */
    DOS_VOLUME_GUID {
        @Override
        public String apply(Path v, Optional<Function<String, RuntimeException>> exceptionCtor) {
            return "\\\\.\\" + VOLUME_GUID.apply(v, exceptionCtor).substring("\\\\?\\".length());
        }
    }

    ;

    public abstract String apply(Path v, Optional<Function<String, RuntimeException>> exceptionCtor);

    public String apply(Path v) {
        return apply(v, Optional.of(TKit::throwSkippedException));
    }

    public boolean isSupportedByJava() {
        return switch (this) {
            case EXTENDED_DRIVE, EXTENDED_UNC, UNC -> true;
            default -> false;
        };
    }


    /**
     * Detects the path format from its root prefix without accessing the file system
     * or validating the remainder of the path.
     */
    public static Optional<WinPathFormat> detectPathFormat(String path) {
        Objects.requireNonNull(path);

        if (path.startsWith("\\\\?\\") || path.startsWith("\\\\.\\")) {
            var dos = path.charAt(2) == '.';
            var rootOffset = 4;

            var unc = "UNC\\";
            if (path.regionMatches(true, rootOffset, unc, 0, unc.length())
                    && isValidUncPath(path, rootOffset + unc.length())) {
                return Optional.of(dos ? DOS_EXTENDED_UNC : EXTENDED_UNC);
            }

            if (VOLUME_GUID_REGEXP.matcher(path).region(rootOffset, path.length()).lookingAt()) {
                return Optional.of(dos ? DOS_VOLUME_GUID : VOLUME_GUID);
            }

            if (DRIVE_REGEXP.matcher(path).region(rootOffset, path.length()).lookingAt()) {
                return Optional.of(dos ? DEVICE_DRIVE : EXTENDED_DRIVE);
            }

            return Optional.empty();
        }

        return path.startsWith("\\\\") && isValidUncPath(path, 2) ? Optional.of(UNC) : Optional.empty();
    }

    /**
     * Optionally maps the given {@link Executor} to such that utilizes PowerShell
     * to run the configured executable if its path is such that it can not be
     * executed by {@link ProcessBuilder} (e.g.: it can't execute paths starting
     * with \\.\, \\?\UNC\, \\?\Volume{GUID} prefixes).
     */
    public static Executor mapExecutor(Executor exec) {

        var executablePath = exec.getExecutableAsString();
        if (!TKit.isWindows() || executablePath.isEmpty()) {
            return exec;
        }

        var executable = executablePath.orElseThrow();
        var format = detectPathFormat(executable);
        if (format.isEmpty() || format.orElseThrow() == UNC) {
            if (executable.length() < WindowsHelper.WIN_MAX_PATH) {
                return exec;
            }

            if (format.isEmpty()) {
                executable = EXTENDED_DRIVE.apply(Path.of(executable));
            }
        }

        var commandLine = new ArrayList<String>();
        commandLine.add(executable);
        commandLine.addAll(exec.getAllArguments());

        // Apply Base64 encoding to the command-line string to ensure it is passed
        // verbatim without any interpretation to the inside of the execute.ps1 script.
        // Build the command-line string from the command-line string array in Java to simplify maintenance.
        var encodedCmdLine = Base64.getEncoder().encodeToString(
                toCreateProcessCommandLine(commandLine).getBytes(StandardCharsets.UTF_8));

        return exec.copy().clearArguments()
                .setExecutable(WindowsHelper.PowerShellPath())
                .addArguments("-NoLogo", "-NoProfile", "-NonInteractive",
                        "-ExecutionPolicy", "Unrestricted",
                        "-File", TKit.TEST_SRC_ROOT.resolve("resources/execute.ps1").toString(),
                        "-InputExecutable", executable,
                        "-CommandLineBase64", encodedCmdLine,
                        // Distinguish failure to start the launcher from a launcher error.
                        "-ErrorExitCode", "125");
    }

    private static void checkStartsWithDrive(Path path) {
        var rootPath = path.getRoot();
        if (rootPath == null) {
            throw new IllegalArgumentException("Path without the root: [%s]".formatted(path));
        }
        var root = rootPath.toString();
        if (root.length() != 3 || root.charAt(1) != ':') {
            throw new IllegalArgumentException("A local drive path is required: [%s]".formatted(path));
        }
    }

    private static String uncPath(Path path, Optional<Function<String, RuntimeException>> exceptionCtor) {
        checkStartsWithDrive(path);
        var unc = "\\\\localhost\\%s$\\%s".formatted(
                path.getRoot().toString().charAt(0), path.getRoot().relativize(path));

        exceptionCtor.ifPresent(ec -> {
            try {
                if (!Files.isSameFile(path, Path.of(unc))) {
                    throw ec.apply("Loopback share does not alias [%s]".formatted(path));
                }
            } catch (IOException ex) {
                throw ec.apply("Loopback share unavailable for [%s]: %s".formatted(path, ex));
            }
        });

        return unc;
    }

    private static boolean isValidUncPath(String path, int offset) {
        var serverEnd = path.indexOf('\\', offset);
        if (serverEnd == offset || serverEnd == -1) {
            return false;
        }

        var shareStart = serverEnd + 1;
        return shareStart < path.length() && path.charAt(shareStart) != '\\';
    }

    /**
     * Builds escaped command line string for CreateProcessW() WINAPI.
     * <p>
     * Based on https://holyblackcat.github.io/blog/2026/09/05/escaping-createprocess-arguments.html
     */
    static String toCreateProcessCommandLine(List<String> command) {

        var result = new StringBuilder();

        for (var arg : command) {

            if (arg.indexOf('\0') >= 0) {
                throw new IllegalArgumentException("Command line arguments cannot contain NUL");
            }

            if (!result.isEmpty()) {
                result.append(' ');
            }

            if (!arg.isEmpty() && arg.chars().noneMatch(ch -> {
                return ch == '"' || Character.isWhitespace(ch);
            })) {
                result.append(arg);
                continue;
            }

            result.append('"');
            int backslashes = 0;
            for (int i = 0; i < arg.length(); i++) {
                char ch = arg.charAt(i);
                // Double backslashes before quotes and escape embedded quotes.
                if (ch == '"') {
                    result.repeat('\\', backslashes + 1);
                }
                result.append(ch);
                backslashes = (ch == '\\' ? backslashes + 1 : 0);
            }
            result.repeat('\\', backslashes).append('"');
        }

        return result.toString();
    }

    private static final Pattern VOLUME_GUID_REGEXP = Pattern.compile(
            "Volume\\{\\p{XDigit}{8}(?:-\\p{XDigit}{4}){3}-\\p{XDigit}{12}\\}\\\\", Pattern.CASE_INSENSITIVE);

    private static final Pattern DRIVE_REGEXP = Pattern.compile("[a-z]:\\\\", Pattern.CASE_INSENSITIVE);
}
