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


import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import jdk.internal.util.OperatingSystem;
import jdk.jpackage.internal.util.Slot;
import jdk.jpackage.test.Annotations.Parameter;
import jdk.jpackage.test.Annotations.Test;
import jdk.jpackage.test.CfgFile;
import jdk.jpackage.test.Executor;
import jdk.jpackage.test.HelloApp;
import jdk.jpackage.test.JPackageCommand;
import jdk.jpackage.test.PathOperation;
import jdk.jpackage.test.TKit;
import jdk.jpackage.test.WinVirtualDrive;

/*
 * @test
 * @summary Tests the initialization of jpackage's app launcher
 * @library /test/jdk/tools/jpackage/helpers
 * @build jdk.jpackage.test.*
 * @compile -Xlint:all -Werror AppLauncherBootstrapTest.java
 * @run main/othervm/timeout=2880 -Xmx512m jdk.jpackage.test.Main
 *  --jpt-run=AppLauncherBootstrapTest
 */

public final class AppLauncherBootstrapTest {

    /**
     * Verify discovery of the app's configuration and runtime when the app launcher
     * is started through a symlink.
     */
    @Test(ifNotOS = OperatingSystem.WINDOWS)
    @Parameter("RELATIVE")
    @Parameter("ABSOLUTE")
    @Parameter("RELATIVE_CHAIN")
    @Parameter("ABSOLUTE_CHAIN")
    public static void testLauncherSymlink(LauncherSymlink symlinkType) throws IOException {

        var cmd = printJavaHomeApp();

        cmd.executeAndAssertImageCreated();

        var launcher = symlinkType.createChain(cmd.appLauncherPath().toAbsolutePath());

        TKit.assertTrue(Files.isSameFile(launcher, cmd.appLauncherPath()),
                "Check the symlink resolves to the app launcher");

        var result = HelloApp.configureAndExecute(0, new Executor()
                .saveOutput()
                .dumpOutput()
                .setExecutable(launcher)
                .setDirectory(TKit.createTempDirectory("cwd").toAbsolutePath()));

        TKit.assertTextStream(
                "java.home=%s".formatted(cmd.appLayout().runtimeHomeDirectory().toRealPath())
        ).predicate(String::equals).apply(result.stdout());
    }

    enum LauncherSymlink {
        RELATIVE(true, 1),
        ABSOLUTE(false, 1),
        RELATIVE_CHAIN(true, 2),
        ABSOLUTE_CHAIN(false, 2),
        ;

        LauncherSymlink(boolean relative, int linkCount) {
            if (linkCount <= 0) {
                throw new IllegalArgumentException();
            }
            this.relative = relative;
            this.linkCount = linkCount;
        }

        Path createChain(Path appLauncher) throws IOException {
            if (!appLauncher.isAbsolute()) {
                throw new IllegalArgumentException();
            }
            for (int i = 0; i < linkCount; i++) {
                var alias = TKit.createTempDirectory("alias").resolve("a").toAbsolutePath();
                var target = relative ? alias.getParent().relativize(appLauncher) : appLauncher;
                appLauncher = Files.createSymbolicLink(alias, target);
            }
            return appLauncher;
        }

        private final boolean relative;
        private final int linkCount;
    }

    /**
     * Test that dislocated Unix launcher rejects to start.
     * <p>
     * Exercises AppImage::fromAppLauncher().
     */
    @Test(ifNotOS = OperatingSystem.WINDOWS)
    @Parameter(value = {"other"}, ifOS = OperatingSystem.LINUX)
    @Parameter(value = {"Bin"}, ifOS = OperatingSystem.LINUX)
    @Parameter(value = {"lib"}, ifOS = OperatingSystem.LINUX)
    @Parameter(value = {"Contents"}, ifOS = OperatingSystem.MACOS)
    @Parameter(value = {"Contents/Other"}, ifOS = OperatingSystem.MACOS)
    @Parameter(value = {"Other/MacOS"}, ifOS = OperatingSystem.MACOS)
    public static void testDislocated(String subdir) throws IOException {

        final var cmd = printJavaHomeApp().setFakeRuntime();

        cmd.executeAndAssertImageCreated();

        var dislocatedLauncher = cmd.outputBundle().resolve(subdir).resolve(cmd.appLauncherPath().getFileName());
        Files.createDirectories(dislocatedLauncher.getParent());
        Files.copy(cmd.appLauncherPath(), dislocatedLauncher);

        dislocatedLauncher = dislocatedLauncher.toRealPath();

        var result = HelloApp.configureAndExecute(1,
                new Executor().saveOutput().dumpOutput().setExecutable(dislocatedLauncher));

        TKit.assertTextStream(
                "Dislocated app launcher: \"%s\"".formatted(dislocatedLauncher)
        ).predicate(String::equals).apply(result.stderr());

    }

    /**
     * Test that the relative path set as the value of the "app.runtime" property
     * causes the app launcher to fail to start.
     */
    @Test
    @Parameter(value = {"EMPTY", "false"})
    @Parameter(value = {"RUNTIME_HOME", "false"})
    @Parameter(value = {"RUNTIME_HOME", "true", "ABSOLUTE"})
    @Parameter(value = {"RUNTIME", "true", "ABSOLUTE"}, ifOS = OperatingSystem.MACOS)
    @Parameter(value = {"RUNTIME", "false"}, ifOS = OperatingSystem.MACOS)
    @Parameter(value = {"RUNTIME_HOME", "false", "ABSOLUTE", "WIN_DRIVE_RELATIVE"}, ifOS = OperatingSystem.WINDOWS)
    @Parameter(value = {"RUNTIME_HOME", "true", "ABSOLUTE", "FORWARD_SLASHES"}, ifOS = OperatingSystem.WINDOWS)
    @Parameter(value = {"RUNTIME_HOME", "false", "ABSOLUTE", "FORWARD_SLASHES", "WIN_DRIVE_RELATIVE"}, ifOS = OperatingSystem.WINDOWS)
    @Parameter(value = {"ROOT_FOO", "false"}, ifOS = OperatingSystem.WINDOWS)
    @Parameter(value = {"ROOT_FOO", "false", "FORWARD_SLASHES"}, ifOS = OperatingSystem.WINDOWS)
    public static void testAppRuntimePath(
            AppRuntimePath spec, boolean isAbsolute, PathOperation... pathOperations) {
        testAppRuntimePath(AppRuntimePath.combine(spec, List.of(pathOperations)), isAbsolute);
    }

    /**
     * Test how it handles drive letter as the value of the "app.runtime" property.
     * Windows-specific.
     */
    @Test(ifOS = OperatingSystem.WINDOWS)
    @Parameter(value = {"true", "ABSOLUTE"})
    @Parameter(value = {"false", "WIN_DRIVE_RELATIVE"})
    @Parameter(value = {"true", "FORWARD_SLASHES"})
    public static void testAppRuntimePathAtDriveRoot(boolean isAbsolute, PathOperation... pathOperations) {

        var virtualDrive = Slot.<WinVirtualDrive>createEmpty();

        try {
            testAppRuntimePath(AppRuntimePath.combine(cmd -> {
                virtualDrive.set(new WinVirtualDrive(cmd.appRuntimeDirectory().toAbsolutePath()));
                return virtualDrive.get().drive() + "\\";
            }, List.of(pathOperations)), isAbsolute);
        } finally {
            virtualDrive.find().ifPresent(WinVirtualDrive::close);
        }
    }

    /**
     * Test how it handles various formats of Windows paths in "app.runtime"
     * property.
     * <p>
     * No need to support formats that cause Java initialization failure in jpackage
     * app launcher.
     */
    @Test(ifOS = OperatingSystem.WINDOWS)
    @Parameter(value = {"WIN_DEVICE_DRIVE", "false"})
    @Parameter(value = {"WIN_VOLUME_GUID", "false"})
    @Parameter(value = {"WIN_DOS_VOLUME_GUID", "false"})
    @Parameter(value = {"WIN_DOS_EXTENDED_UNC", "false"})
    @Parameter(value = {"WIN_UNC", "true"})
    @Parameter(value = {"WIN_EXTENDED_UNC", "true"})
    @Parameter(value = {"WIN_EXTENDED_DRIVE", "true"})
    public static void testAppRuntimeWinPathFormat(PathOperation format, boolean expectSuccess) {

        final var cmd = printJavaHomeApp();

        cmd.executeAndAssertImageCreated();

        final var appRuntime = TKit.reduce(List.of(
                PathOperation.ABSOLUTE, format)).apply(AppRuntimePath.RUNTIME_HOME.apply(cmd));

        final var cfgFilePath = cmd.appLauncherCfgPath(null);
        CfgFile.load(cfgFilePath)
                .add(new CfgFile().addEscapedValue("Application", "app.runtime", appRuntime))
                .save(cfgFilePath);

        var executor = new Executor()
                .setEnvVar("JPACKAGE_DEBUG", "true")
                .saveOutput().dumpOutput()
                .setExecutable(cmd.appLauncherPath());

        var successOutputVerifier = TKit.assertTextStream(Pattern.compile("^java.home=.*$"));

        var result = HelloApp.configureEnvironment(executor).executeWithoutExitCodeCheck();
        if (expectSuccess) {
            result.assertExitCodeIsZero();
            successOutputVerifier.apply(result.stdout());
        } else {
            TKit.assertNotEquals(0, result.getExitCode(), String.format(
                    "Check command %s exited NOT with %d code",
                    result.base().execAttrs().printableCommandLine(), 0));
            successOutputVerifier.negate().apply(result.getOutput());
        }

        TKit.assertTextStream((switch (format) {
            case WIN_DOS_VOLUME_GUID -> {
                // Even though \\.\Volume{GUID}\ is a valid path according to
                // https://learn.microsoft.com/en-us/dotnet/standard/io/file-path-formats#dos-device-paths
                // the WIN API used by the app launcher can't handle it.
                yield "Failed to find JVM in \"%s\" directory.";
            }
            default -> {
                // Require DLL loading and JLI_Launch() lookup to succeed even if the runtime fails.
                // This trace is emitted by jvmLauncherStartJvm(), after both have succeeded.
                // The presence of this message in the log proves that the app launcher can
                // handle the given path format and succeeds in loading the JLI DLL.
                yield "jli lib: [%s\\bin\\jli.dll]";
            }
        }).formatted(appRuntime)).apply(result.stderr());
    }

    private static void testAppRuntimePath(Function<JPackageCommand, String> factory, boolean isAbsolute) {

        final var cmd = printJavaHomeApp();

        cmd.executeAndAssertImageCreated();

        final var appRuntime = factory.apply(cmd);

        final var cfgFilePath = cmd.appLauncherCfgPath(null);
        CfgFile.load(cfgFilePath)
                .add(new CfgFile().addEscapedValue("Application", "app.runtime", appRuntime))
                .save(cfgFilePath);

        var executor = new Executor()
                .setEnvVar("JPACKAGE_DEBUG", "true")
                .saveOutput().dumpOutput()
                .setExecutable(cmd.appLauncherPath());
        if (!isAbsolute) {
            var varName = switch (OperatingSystem.current()) {
                case WINDOWS -> "PATH";
                case LINUX -> "LD_LIBRARY_PATH";
                case MACOS -> "DYLD_LIBRARY_PATH";
                default -> {
                    throw new AssertionError();
                }
            };
            executor.setEnvVar(varName,
                    Path.of("").toAbsolutePath() + File.pathSeparator + Optional.ofNullable(System.getenv(varName)).orElse(""));
        }

        var result = HelloApp.configureAndExecute(isAbsolute ? 0 : 1, executor);
        if (!isAbsolute) {
            TKit.assertTextStream(
                    "Runtime directory path \"%s\" is not absolute.".formatted(appRuntime)
            ).predicate(String::equals).apply(result.stderr());
        }
    }

    enum AppRuntimePath implements Function<JPackageCommand, String> {
        EMPTY {
            @Override
            public String apply(JPackageCommand cmd) {
                return "";
            }
        },
        RUNTIME_HOME {
            @Override
            public String apply(JPackageCommand cmd) {
                return cmd.appLayout().runtimeHomeDirectory().toString();
            }
        },
        RUNTIME {
            @Override
            public String apply(JPackageCommand cmd) {
                return cmd.appRuntimeDirectory().toString();
            }
        },
        ROOT_FOO {
            @Override
            public String apply(JPackageCommand cmd) {
                return File.separator + "foo";
            }
        },

        ;

        static Function<JPackageCommand, String> combine(Function<JPackageCommand, String> origin, List<UnaryOperator<String>> mods) {
            Objects.requireNonNull(origin);
            var mod = TKit.reduce(mods);
            return cmd -> {
                return mod.apply(origin.apply(cmd));
            };
        }
    }

    private static JPackageCommand printJavaHomeApp() {
        return JPackageCommand.helloAppImage(TKit.TEST_SRC_ROOT.resolve("apps/PrintEnv.java") + "*Hello")
                .addArguments("--arguments", "--print-sys-prop=java.home")
                .setArgumentValue("--name", "foo")
                .ignoreFakeRuntime();
    }
}
