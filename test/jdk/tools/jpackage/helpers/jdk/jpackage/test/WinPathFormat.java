/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Extended forms of paths on Windows.
 */
public enum WinPathFormat {

    EXTENDED_DRIVE {
        @Override
        public String apply(Path v, Optional<Function<String, RuntimeException>> exceptionCtor) {
            checkStartsWithDrive(v);
            return "\\\\?\\" + v;
        }
    },

    DEVICE_DRIVE {
        @Override
        public String apply(Path v, Optional<Function<String, RuntimeException>> exceptionCtor) {
            checkStartsWithDrive(v);
            return "\\\\.\\" + v;
        }
    },

    UNC {
        @Override
        public String apply(Path v, Optional<Function<String, RuntimeException>> exceptionCtor) {
            return uncPath(v, exceptionCtor);
        }
    },

    EXTENDED_UNC {
        @Override
        public String apply(Path v, Optional<Function<String, RuntimeException>> exceptionCtor) {
            return "\\\\?\\UNC\\" + uncPath(v, exceptionCtor).substring(2);
        }
    },

    DOS_EXTENDED_UNC {
        @Override
        public String apply(Path v, Optional<Function<String, RuntimeException>> exceptionCtor) {
            return "\\\\.\\" + EXTENDED_UNC.apply(v, exceptionCtor).substring("\\\\?\\".length());
        }
    },

    VOLUME_GUID {
        @Override
        public String apply(Path v, Optional<Function<String, RuntimeException>> exceptionCtor) {
            checkStartsWithDrive(v);

            var root = v.getRoot();

            var exec = Executor.of("mountvol.exe", root.toString(), "/L").saveOutput();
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
     * executed by {@link ProcessBuilder}.
     */
    public static Executor mapExecutor(Executor exec) {
        return Optional.of(exec).filter(v -> {
            return TKit.isWindows() && v.getExecutableAsString().flatMap(WinPathFormat::detectPathFormat).map(format -> {
                return switch (format) {
                    case UNC -> false;
                    default -> true;
                };
            }).orElse(false);
        }).map(v -> {

            if (!exec.getAllArguments().isEmpty()) {
                // Implement running the command with arguments in PowerShell if needed.
                throw new UnsupportedOperationException();
            }

            //
            // Use cmd.exe or PowerShell to run an executable specified with the path starting
            // with \\.\, \\?\UNC\, \\?\Volume{GUID}, and any other prefix that
            // java.lang.ProcessBuilder can not handle.
            //
            // cmd.exe has quirky executable resolution that requires stripping of the ".exe" extension
            // from the executable path if the path starts with \\?\, \\?\Volume{GUID} prefixes.
            // Otherwise, it fails to run it and spits out "The system cannot find the path specified." error.
            //
            // cmd.exe doesn't require the extension stripping for paths starting with \\.\ prefix.
            // This is undocumented, and it is unclear if this behavior is consistent.
            //
            // PowerShell doesn't require the extension stripping and thus is preferable.
            //

            var launcherPathEnvVarName = "TEST_JDK_JPACKAGE_LAUNCHER";

            var copy = v.copy();
            copy.setExecutable(WindowsHelper.PowerShellPath());

            // Use a distinct exit code when PowerShell cannot start the launcher.
            copy.addArguments("-NoProfile", "-Command",
                    """
                    try {
                        & $env:%s
                        exit $LASTEXITCODE
                    } catch {
                        [Console]::Error.WriteLine($_)
                        exit 125
                    }
                    """.formatted(launcherPathEnvVarName));

            copy.setEnvVar(launcherPathEnvVarName, v.getExecutableAsString().orElseThrow());

            //
            // Ensure PATHEXT env variable is configured.
            // If unset (as in the case of running this test file with jtreg), PowerShell refuses to run the executable.
            //
            final var exeExt = ".exe";
            var pathextDiff = copy.getEnvVarDiff("PATHEXT");
            if (pathextDiff.remove()) {
                copy.setEnvVar(pathextDiff.name(), exeExt);
            } else {
                var pathext = pathextDiff.value().orElseGet(() -> {
                    return Optional.ofNullable(System.getenv().get(pathextDiff.name())).orElse("");
                });
                if (!Stream.of(pathext.split(";")).anyMatch(exeExt::equalsIgnoreCase)) {
                    var sb = new StringBuilder(pathext);
                    if (!sb.isEmpty()) {
                        sb.append(';');
                    }
                    sb.append(exeExt);
                    copy.setEnvVar(pathextDiff.name(), sb.toString());
                }
            }

            return copy;
        }).orElse(exec);
    }

    private static void checkStartsWithDrive(Path path) {
        var root = path.getRoot().toString();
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

    private static final Pattern VOLUME_GUID_REGEXP = Pattern.compile(
            "Volume\\{\\p{XDigit}{8}(?:-\\p{XDigit}{4}){3}-\\p{XDigit}{12}\\}\\\\", Pattern.CASE_INSENSITIVE);

    private static final Pattern DRIVE_REGEXP = Pattern.compile("[a-z]:\\\\", Pattern.CASE_INSENSITIVE);
}
