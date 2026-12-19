/*
 * Copyright (c) 2019, 2027, Oracle and/or its affiliates. All rights reserved.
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
import java.io.UncheckedIOException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.spi.ToolProvider;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import jdk.jpackage.internal.util.CommandLineFormat;
import jdk.jpackage.internal.util.CommandOutputControl;
import jdk.jpackage.internal.util.CommandOutputControl.UnexpectedExitCodeException;
import jdk.jpackage.internal.util.CommandOutputControl.UnexpectedResultException;
import jdk.jpackage.internal.util.RetryExecutor;
import jdk.jpackage.internal.util.function.ExceptionBox;
import jdk.jpackage.internal.util.function.ThrowingSupplier;

public final class Executor extends CommandArguments<Executor> {

    public static Executor of(String... cmdline) {
        return of(List.of(cmdline));
    }

    public static Executor of(List<String> cmdline) {
        cmdline.forEach(Objects::requireNonNull);
        return new Executor().setExecutable(cmdline.getFirst()).addArguments(cmdline.subList(1, cmdline.size()));
    }

    public static Executor of(ToolProvider toolProvider, String... args) {
        return new Executor().setToolProvider(toolProvider).addArguments(List.of(args));
    }

    public Executor() {
        commandOutputControl = new CommandOutputControl()
                .dumpStdout(TKit.state().out())
                .dumpStderr(TKit.state().err());
        envVarsPatch = new EnvironmentPatch(Map.of(), Set.of());
    }

    public Executor(Executor other) {
        toolProvider = other.toolProvider;
        executable = other.executable;
        commandOutputControl = other.commandOutputControl.copy();
        directory = other.directory;
        envVarsPatch = new EnvironmentPatch(other.envVarsPatch);
        winTmpDir = other.winTmpDir;
        addArguments(other.getAllArguments());
    }

    public Executor copy() {
        return new Executor(this);
    }

    public Executor setExecutable(String v) {
        executable = Objects.requireNonNull(v);
        toolProvider = null;
        return this;
    }

    public Executor setExecutable(Path v) {
        return setExecutable(v.toString());
    }

    public Executor setToolProvider(ToolProvider v) {
        toolProvider = Objects.requireNonNull(v);
        executable = null;
        return this;
    }

    public Executor setToolProvider(JavaTool v) {
        return setToolProvider(v.asToolProvider());
    }

    public Optional<ToolProvider> getToolProvider() {
        return Optional.ofNullable(toolProvider);
    }

    public Optional<Path> getExecutable() {
        return getExecutableAsString().map(Path::of);
    }

    public Optional<String> getExecutableAsString() {
        return Optional.ofNullable(executable);
    }

    public Executor setDirectory(Path v) {
        directory = v;
        return this;
    }

    public Executor setExecutable(JavaTool v) {
        return setExecutable(v.getPath());
    }

    public Executor removeEnvVar(String envVarName) {
        envVarsPatch.remove(envVarName);
        return this;
    }

    public Executor setEnvVar(String envVarName, String envVarValue) {
        envVarsPatch.set(envVarName, envVarValue);
        return this;
    }

    public Executor setWindowsTmpDir(String tmp) {
        if (!TKit.isWindows()) {
            throw new UnsupportedOperationException(
                    "setWindowsTmpDir is only valid on Windows platform");
        }
        winTmpDir = tmp;
        return this;
    }

    public Executor saveOutput() {
        return saveOutput(true);
    }

    public Executor saveOutput(boolean v) {
        commandOutputControl.saveOutput(v);
        return this;
    }

    public Executor saveFirstLineOfOutput() {
        commandOutputControl.saveFirstLineOfOutput();
        return this;
    }

    public Executor dumpOutput() {
        return dumpOutput(true);
    }

    public Executor dumpOutput(boolean v) {
        commandOutputControl.dumpOutput(v);
        return this;
    }

    public Executor discardStdout(boolean v) {
        commandOutputControl.discardStdout(v);
        return this;
    }

    public Executor discardStdout() {
        return discardStdout(true);
    }

    public Executor discardStderr(boolean v) {
        commandOutputControl.discardStderr(v);
        return this;
    }

    public Executor discardStderr() {
        return discardStderr(true);
    }

    public Executor binaryOutput(boolean v) {
        commandOutputControl.binaryOutput(v);
        return this;
    }

    public Executor binaryOutput() {
        return binaryOutput(true);
    }

    public Executor charset(Charset v) {
        commandOutputControl.charset(v);
        return this;
    }

    public Charset charset() {
        return commandOutputControl.charset();
    }

    public Executor storeOutputInFiles(boolean v) {
        commandOutputControl.storeOutputInFiles(v);
        return this;
    }

    public Executor storeOutputInFiles() {
        return storeOutputInFiles(true);
    }

    public Executor processListener(Consumer<Process> v) {
        commandOutputControl.processListener(v);
        return this;
    }

    public record Result(CommandOutputControl.Result base) {
        public Result {
            Objects.requireNonNull(base);
        }

        public Result(int exitCode) {
            this(new CommandOutputControl.Result(exitCode));
        }

        public List<String> getOutput() {
            return base.content();
        }

        public String getFirstLineOfOutput() {
            return getOutput().getFirst();
        }

        public List<String> stdout() {
            return base.stdout();
        }

        public List<String> stderr() {
            return base.stderr();
        }

        public Optional<List<String>> findContent() {
            return base.findContent();
        }

        public Optional<List<String>> findStdout() {
            return base.findStdout();
        }

        public Optional<List<String>> findStderr() {
            return base.findStderr();
        }

        public byte[] byteContent() {
            return base.byteContent();
        }

        public byte[] byteStdout() {
            return base.byteStdout();
        }

        public byte[] byteStderr() {
            return base.byteStderr();
        }

        public Optional<byte[]> findByteContent() {
            return base.findByteContent();
        }

        public Optional<byte[]> findByteStdout() {
            return base.findByteStdout();
        }

        public Optional<byte[]> findByteStderr() {
            return base.findByteStderr();
        }

        public Result toCharacterResult(Charset charset, boolean keepByteContent) {
            try {
                return new Result(base.toCharacterResult(charset, keepByteContent));
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }

        public Result assertExitCodeIs(int main, int... other) {
            if (other.length != 0) {
                return assertExitCodeIs(IntStream.concat(IntStream.of(main), IntStream.of(other)).boxed().toList());
            } else {
                return assertExitCodeIs(List.of(main));
            }
        }

        private Result assertExitCodeIs(List<Integer> expectedExitCodes) {
            Objects.requireNonNull(expectedExitCodes);
            switch (expectedExitCodes.size()) {
                case 0 -> {
                    throw new IllegalArgumentException();
                } case 1 -> {
                    long expectedExitCode = expectedExitCodes.getFirst();
                    TKit.assertEquals(expectedExitCode, getExitCode(), String.format(
                            "Check command %s exited with %d code",
                            base.execAttrs().printableCommandLine(), expectedExitCode));
                } default -> {
                    TKit.assertTrue(expectedExitCodes.contains(getExitCode()), String.format(
                            "Check command %s exited with one of %s codes",
                            base.execAttrs().printableCommandLine(), expectedExitCodes.stream().sorted().toList()));
                }
            }
            return this;
        }

        public Result assertExitCodeIsZero() {
            return assertExitCodeIs(0);
        }

        public int getExitCode() {
            return base.getExitCode();
        }

        public String getPrintableCommandLine() {
            return base.execAttrs().printableCommandLine();
        }
    }

    public Result executeWithoutExitCodeCheck() {
        if (toolProvider != null && directory != null) {
            throw new IllegalArgumentException(
                    "Can't change directory when using tool provider");
        }

        return ThrowingSupplier.toSupplier(() -> {
            if (toolProvider != null) {
                return runToolProvider();
            }

            if (executable != null) {
                return runExecutable();
            }

            throw new IllegalStateException("No command to execute");
        }).get();
    }

    Result execute(int mainExitCode, int... otherExitCodes) {
        return executeWithoutExitCodeCheck().assertExitCodeIs(mainExitCode, otherExitCodes);
    }

    public Result execute() {
        return execute(0);
    }

    public String executeAndGetFirstLineOfOutput() {
        return saveFirstLineOfOutput().execute().getOutput().getFirst();
    }

    public List<String> executeAndGetOutput() {
        return saveOutput().execute().getOutput();
    }

    private static class FailedAttemptException extends Exception {
        FailedAttemptException(Exception cause) {
            super(Objects.requireNonNull(cause));
        }

        private static final long serialVersionUID = 1L;
    }

    public RetryExecutor<Result, UnexpectedExitCodeException> retryUntilExitCodeIs(
            int mainExpectedExitCode, int... otherExpectedExitCodes) {
        return new RetryExecutor<Result, UnexpectedExitCodeException>(UnexpectedExitCodeException.class).setExecutable(() -> {
            var result = executeWithoutExitCodeCheck();
            try {
                result.base().expectExitCode(mainExpectedExitCode, otherExpectedExitCodes);
            } catch (UnexpectedResultException ex) {
                if (ex instanceof UnexpectedExitCodeException uecex) {
                    throw uecex; // Pass to exception mapper
                }
                // Unreachable, because the result must always have the exit code, as the executor never runs commands with a timeout.
                throw ExceptionBox.reachedUnreachable();
            }
            return result;
        }).setExceptionMapper((UnexpectedExitCodeException ex) -> {
            createResult(ex.getResult()).assertExitCodeIs(mainExpectedExitCode, otherExpectedExitCodes);
            // Unreachable, because the above `Result.assertExitCodeIs(...)` must throw.
            throw ExceptionBox.reachedUnreachable();
        });
    }

    /**
     * Executes the configured command at most {@code max} times and waits for
     * {@code wait} seconds between each execution until the command exits with
     * {@code expectedCode} exit code.
     *
     * @param expectedExitCode the expected exit code of the command
     * @param max              the maximum times to execute the command
     * @param wait             number of seconds to wait between executions of the
     *                         command
     */
    public Result executeAndRepeatUntilExitCode(int expectedExitCode, int max, int wait) {
        return retryUntilExitCodeIs(expectedExitCode)
                .setAttemptTimeout(wait, TimeUnit.SECONDS)
                .setMaxAttemptsCount(max)
                .executeUnchecked();
    }

    /**
     * Calls {@code task.get()} at most {@code max} times and waits for {@code wait}
     * seconds between each call until {@code task.get()} invocation returns without
     * throwing {@link RuntimeException} exception.
     * <p>
     * Returns the object returned by the first {@code task.get()} invocation that
     * didn't throw an exception or rethrows the last exception if all of
     * {@code max} attempts ended in exception being thrown.
     *
     * @param task the object of which to call {@link Supplier#get()} function
     * @param max  the maximum times to execute the command
     * @param wait number of seconds to wait between executions of the
     */
    public static <T> T tryRunMultipleTimes(Supplier<T> task, int max, int wait) {
        return new RetryExecutor<T, FailedAttemptException>(FailedAttemptException.class).setExecutable(() -> {
            try {
                return task.get();
            } catch (RuntimeException ex) {
                throw new FailedAttemptException(ex);
            }
        }).setExceptionMapper((FailedAttemptException ex) -> {
            return (RuntimeException)ex.getCause();
        }).setAttemptTimeout(wait, TimeUnit.SECONDS).setMaxAttemptsCount(max).executeUnchecked();

    }

    public static void tryRunMultipleTimes(Runnable task, int max, int wait) {
        tryRunMultipleTimes(() -> {
            task.run();
            return null;
        }, max, wait);
    }

    public List<String> executeWithoutExitCodeCheckAndGetOutput() {
        return saveOutput().executeWithoutExitCodeCheck().getOutput();
    }

    private Path executablePath() {
        var executorPath = Path.of(executable);

        if (directory == null
                || executorPath.isAbsolute()
                || !Set.of(".", "..").contains(executorPath.getName(0).toString())) {
            return executorPath;
        }

        // If relative path to executable is used it seems to be broken when
        // ProcessBuilder changes the directory. On Windows it changes the
        // directory first and on Linux it looks up for executable before
        // changing the directory. Use absolute path to executable to play
        // it safely on all platforms.
        return executorPath.toAbsolutePath();
    }

    private Result runExecutable() throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(executablePath().toString());
        command.addAll(args);
        ProcessBuilder builder = new ProcessBuilder(command);

        StringBuilder sb = new StringBuilder(getPrintableCommandLine());
        sb.append("; ").append(commandOutputControl.description());

        if (directory != null) {
            builder.directory(directory.toFile());
            sb.append(String.format("; in directory [%s]", directory));
        }

        var effectiveEnvVarPatch = envVarsPatch;

        if (winTmpDir != null) {
            effectiveEnvVarPatch = new EnvironmentPatch(effectiveEnvVarPatch);
            effectiveEnvVarPatch.set("TMP", winTmpDir);
        }

        effectiveEnvVarPatch.applyTo(builder);

        return execute(sb, commandOutputControl.createExecutable(builder));
    }

    private Result runToolProvider() throws IOException, InterruptedException {
        final var sb = new StringBuilder(getPrintableCommandLine());
        sb.append("; ").append(commandOutputControl.description());

        return execute(sb, commandOutputControl.createExecutable(toolProvider, args.toArray(String[]::new)));
    }

    private Result execute(StringBuilder traceMsg, CommandOutputControl.Executable exec) throws IOException, InterruptedException {
        Objects.requireNonNull(traceMsg);

        trace("Execute " + traceMsg + "...");

        var result = exec.execute();

        trace("Done. Exit code: " + result.getExitCode());

        return createResult(result);
    }

    private Result createResult(CommandOutputControl.Result baseResult) {
        return new Result(baseResult.copyWithExecutableAttributes(
                new ExecutableAttributes(baseResult.execAttrs(), getPrintableCommandLine())));
    }

    public String getPrintableCommandLine() {
        final String exec;
        String format = "[%s](%d)";
        if (toolProvider == null && executable == null) {
            exec = "<null>";
        } else if (toolProvider != null) {
            format = "tool provider " + format;
            exec = toolProvider.name();
        } else {
            exec = executablePath().toString();
        }

        var cmdline = Stream.of(List.of(exec), args).flatMap(List::stream).toList();

        return String.format(format, CommandLineFormat.DEFAULT.apply(cmdline), cmdline.size());
    }

    private record ExecutableAttributes(CommandOutputControl.ExecutableAttributes base, String printableCommandLine)
            implements CommandOutputControl.ExecutableAttributes {

        ExecutableAttributes {
            Objects.requireNonNull(base);
            if (printableCommandLine.isBlank()) {
                throw new IllegalArgumentException();
            }
        }

        @Override
        public List<String> commandLine() {
            return base.commandLine();
        }
    }

    private static void trace(String msg) {
        TKit.trace(String.format("exec: %s", msg));
    }

    private record EnvironmentPatch(Map<String, String> set, Set<String> remove) {

        EnvironmentPatch {
            set = new HashMap<>(Objects.requireNonNull(set));
            remove = new HashSet<>(Objects.requireNonNull(remove));
        }

        EnvironmentPatch(EnvironmentPatch other) {
            this(other.set(), other.remove());
        }

        void set(String name, String value) {
            Objects.requireNonNull(name);
            Objects.requireNonNull(value);
            findEnvVar(name, set.keySet()).forEach(set::remove);
            findEnvVar(name, remove).forEach(remove::remove);
            set.put(name, value);
        }

        void remove(String name) {
            Objects.requireNonNull(name);
            findEnvVar(name, set.keySet()).forEach(set::remove);
            findEnvVar(name, remove).forEach(remove::remove);
            remove.add(name);
        }

        void applyTo(ProcessBuilder pb) {
            if (set.isEmpty() && remove.isEmpty()) {
                return;
            }

            final var defaultEnv = pb.environment();

            for (var setVar : set.entrySet()) {
                var existingNames = findEnvVar(setVar.getKey(), defaultEnv.keySet());

                if (existingNames.isEmpty()) {
                    trace("Adding %s=[%s] to environment".formatted(setVar.getKey(), setVar.getValue()));
                } else if (!existingNames.stream().map(defaultEnv::get).allMatch(Predicate.isEqual(setVar.getValue()))) {
                    trace("Setting %s=[%s] in environment".formatted(setVar.getKey(), setVar.getValue()));
                    if (existingNames.size() > 1) {
                        // Should never happen, but just in case...
                        existingNames.stream().sorted().skip(1).forEach(existingName -> {
                            trace("Clearing %s in environment".formatted(existingName));
                        });
                    }
                } else {
                    continue;
                }

                defaultEnv.keySet().removeAll(existingNames);
                defaultEnv.put(setVar.getKey(), setVar.getValue());
            }

            for (var removeVar : remove) {
                findEnvVar(removeVar, defaultEnv.keySet()).forEach(existingName -> {
                    trace("Clearing %s in environment".formatted(existingName));
                    defaultEnv.remove(existingName);
                });
            }
        }

        private static boolean envVarNameEquals(String a, String b) {
            Objects.requireNonNull(a);
            Objects.requireNonNull(b);
            return TKit.isWindows() ? a.equalsIgnoreCase(b) : a.equals(b);
        }

        private static List<String> findEnvVar(String envVarName, Collection<String> envVarNames) {
            Objects.requireNonNull(envVarName);
            return envVarNames.stream().filter(v -> {
                return envVarNameEquals(envVarName, v);
            }).toList();
        }
    }

    private ToolProvider toolProvider;
    private String executable;
    private final CommandOutputControl commandOutputControl;
    private Path directory;
    private final EnvironmentPatch envVarsPatch;
    private String winTmpDir;
}
