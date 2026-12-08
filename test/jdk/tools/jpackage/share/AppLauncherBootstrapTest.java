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

import static jdk.jpackage.internal.util.function.ThrowingSupplier.toSupplier;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import jdk.internal.util.OperatingSystem;
import jdk.jpackage.internal.util.FileUtils;
import jdk.jpackage.internal.util.Slot;
import jdk.jpackage.test.Annotations.Parameter;
import jdk.jpackage.test.Annotations.ParameterSupplier;
import jdk.jpackage.test.Annotations.Test;
import jdk.jpackage.test.CfgFile;
import jdk.jpackage.test.Executor;
import jdk.jpackage.test.HelloApp;
import jdk.jpackage.test.JPackageCommand;
import jdk.jpackage.test.JavaAppDesc;
import jdk.jpackage.test.JavaTool;
import jdk.jpackage.test.PathOperation;
import jdk.jpackage.test.TKit;
import jdk.jpackage.test.WinPathFormat;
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
     * Test how it handles the value of the "app.runtime" property.
     */
    @Test
    @Parameter(value = {"RUNTIME_HOME", "false"})
    @Parameter(value = {"RUNTIME_HOME", "true", "ABSOLUTE"})
    @Parameter(value = {"RUNTIME", "true", "ABSOLUTE"}, ifOS = OperatingSystem.MACOS)
    @Parameter(value = {"RUNTIME", "false"}, ifOS = OperatingSystem.MACOS)
    @Parameter(value = {"RUNTIME_HOME", "true", "ABSOLUTE", "FORWARD_SLASHES"}, ifOS = OperatingSystem.WINDOWS)
    @Parameter(value = {"RUNTIME_HOME", "true", "ABSOLUTE", "APPEND_SEPARATOR", "APPEND_SEPARATOR"})
    @Parameter(value = {"RUNTIME_HOME", "true", "ABSOLUTE", "APPEND_SEPARATOR"})
    @Parameter(value = {"RUNTIME", "true", "ABSOLUTE", "APPEND_SEPARATOR", "APPEND_SEPARATOR"}, ifOS = OperatingSystem.MACOS)
    @Parameter(value = {"RUNTIME", "true", "ABSOLUTE", "APPEND_SEPARATOR"}, ifOS = OperatingSystem.MACOS)
    public static void testAppRuntime(
            AppRuntimePath spec, boolean isAbsolute, PathOperation... pathOperations) {
        testAppRuntime(AppRuntimePath.combine(spec, List.of(pathOperations)), isAbsolute);
    }

    /**
     * Test how it handles drive letter as the value of the "app.runtime" property.
     * Windows-specific.
     */
    @Test(ifOS = OperatingSystem.WINDOWS)
    @Parameter(value = {"true", "ABSOLUTE"})
    @Parameter(value = {"false", "WIN_DRIVE_RELATIVE"})
    @Parameter(value = {"true", "FORWARD_SLASHES"})
    public static void testAppRuntimeAtDriveRoot(boolean isAbsolute, PathOperation... pathOperations) {

        var virtualDrive = Slot.<WinVirtualDrive>createEmpty();

        try {
            testAppRuntime(AppRuntimePath.combine(cmd -> {
                virtualDrive.set(new WinVirtualDrive(cmd.appRuntimeDirectory().toAbsolutePath()));
                return virtualDrive.get().drive() + "\\";
            }, List.of(pathOperations)), isAbsolute);
        } finally {
            virtualDrive.find().ifPresent(WinVirtualDrive::close);
        }
    }

    /**
     * Test how it handles "app.runtime" property set to runtime directory/bundle.
     * macOS-specific.
     */
    @Test(ifOS = OperatingSystem.MACOS)
    @Parameter(value = {"true", "true"})
    @Parameter(value = {"false", "true"})
    @Parameter(value = {"false", "false"})
    public static void testMacAppRuntime(boolean withDirect, boolean withHome) throws IOException {

        var appRuntime = TKit.createTempDirectory("runtime").toRealPath().resolve("data");
        var appRuntimeHome = appRuntime.resolve("Contents/Home");
        if (withDirect || withHome) {
            new Executor().setToolProvider(JavaTool.JLINK).addArguments(
                    "--output", (withDirect ? appRuntime : appRuntimeHome).toString(),
                    "--add-modules", "java.desktop",
                    "--strip-debug",
                    "--no-header-files",
                    "--no-man-pages").execute();

            if (withHome && withDirect) {
                FileUtils.copyRecursive(appRuntime, appRuntimeHome);
            }
        }

        var cmd = printJavaHomeApp().setFakeRuntime();
        cmd.executeAndAssertImageCreated();

        final var cfgFilePath = cmd.appLauncherCfgPath(null);
        CfgFile.load(cfgFilePath)
                .add(new CfgFile().addEscapedValue("Application", "app.runtime", appRuntime.toString()))
                .save(cfgFilePath);

        var result = HelloApp.configureEnvironment(new Executor().setExecutable(cmd.appLauncherPath())
                .saveOutput().dumpOutput()).executeWithoutExitCodeCheck();

        result.assertExitCodeIs(withDirect || withHome ? 0 : 1);

        if (withDirect) {
            assertJavaHome(appRuntime, result);
        } else if (withHome) {
            assertJavaHome(appRuntimeHome, result);
        } else {
            assertNoJavaHome(result);
            TKit.assertTextStream("Failed to find JVM in \"%s\" directory.".formatted(appRuntime)).apply(result.stderr());
        }
    }

    /**
     * Test how it handles various formats of Windows paths for starting the app launcher.
     */
    @Test(ifOS = OperatingSystem.WINDOWS)
    @ParameterSupplier
    public static void testLauncherWinPathFormat(UnaryOperator<String> format) {

        final var cmd = printJavaHomeApp().setFakeRuntime();

        cmd.executeAndAssertImageCreated();

        final var appRuntime = JPackageCommand.createInputRuntimeImage().toAbsolutePath();

        final var launcherPath = format.apply(cmd.appLauncherPath().toAbsolutePath().toString());

        final var cfgFilePath = cmd.appLauncherCfgPath(null);
        CfgFile.loadMutable(cfgFilePath).mutate(cfg -> {
            cfg.addEscapedValue("Application", "app.runtime", appRuntime.toString());
            if (!WinPathFormat.detectPathFormat(launcherPath).map(WinPathFormat::isSupportedByJava).orElse(true)) {
                cfg.removeAllValues("Application", "app.classpath");
                cfg.addEscapedValue("Application", "app.classpath", cmd.inputDir().resolve(APP_DESC.jarFileName()).toString());
            }
        }).save(cfgFilePath);

        var executor = WinPathFormat.mapExecutor(new Executor()
                .setEnvVar("JPACKAGE_DEBUG", "true")
                .saveOutput().dumpOutput()
                .setExecutable(launcherPath));

        assertJavaHome(appRuntime, HelloApp.configureEnvironment(executor).execute());
    }

    /**
     * Test how it handles various formats of Windows paths in "app.runtime"
     * property.
     * <p>
     * No need to support formats that cause Java initialization failure in jpackage
     * app launcher.
     */
    @Test(ifOS = OperatingSystem.WINDOWS)
    @ParameterSupplier
    public static void testAppRuntimeWinPathFormat(UnaryOperator<String> format, boolean expectSuccess) {

        final var cmd = printJavaHomeApp().setFakeRuntime();

        cmd.executeAndAssertImageCreated();

        final var appRuntime = format.apply(JPackageCommand.createInputRuntimeImage().toAbsolutePath().toString());

        final var cfgFilePath = cmd.appLauncherCfgPath(null);
        CfgFile.load(cfgFilePath)
                .add(new CfgFile().addEscapedValue("Application", "app.runtime", appRuntime))
                .save(cfgFilePath);

        var executor = new Executor()
                .setEnvVar("JPACKAGE_DEBUG", "true")
                .saveOutput().dumpOutput()
                .setExecutable(cmd.appLauncherPath());

        var result = HelloApp.configureEnvironment(executor).executeWithoutExitCodeCheck();
        if (expectSuccess) {
            result.assertExitCodeIsZero();
            assertJavaHome(WinPathFormat.detectPathFormat(appRuntime).map(pathFormat -> {
                return switch (pathFormat) {
                    case EXTENDED_UNC -> WIN_EXTENDED_UNC_PREFIX + appRuntime.substring(WIN_EXTENDED_UNC_PREFIX.length());
                    default -> appRuntime;
                };
            }).orElse(appRuntime), result);
        } else {
            TKit.assertNotEquals(0, result.getExitCode(), String.format(
                    "Check command %s exited NOT with %d code",
                    result.base().execAttrs().printableCommandLine(), 0));
            assertNoJavaHome(result);
        }

        // Require DLL loading and JLI_Launch() lookup to succeed even if the runtime fails.
        // This trace is emitted by jvmLauncherStartJvm(), after both have succeeded.
        // The presence of this message in the log proves that the app launcher can
        // handle the given path format and succeeds in loading the JLI DLL.
        var regexp = Pattern.quote("jli lib: [%s\\bin\\jli.dll]".formatted(appRuntime));

        switch (WinPathFormat.detectPathFormat(appRuntime).orElseThrow()) {
            case DOS_VOLUME_GUID -> {
                // Even though \\.\Volume{GUID}\ is a valid path according to
                // https://learn.microsoft.com/en-us/dotnet/standard/io/file-path-formats#dos-device-paths
                // the WIN API used by the app launcher can't handle it.
                // This, however, is specific to the Windows version/update, so use it as a backup.
                regexp = "%s|%s".formatted(regexp,
                        Pattern.quote("Failed to find JVM in \"%s\" directory.".formatted(appRuntime)));
            }
            default -> {}
        }

        TKit.assertTextStream(Pattern.compile(
                regexp, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE)).apply(result.stderr());
    }

    public static Collection<Object[]> testAppRuntimeWinPathFormat() {

        UnaryOperator<UnaryOperator<String>> prefixToLowerCase = op -> {
            return TKit.reduce(List.of(op, PathOperation.WIN_TO_LOWER_PREFIX));
        };

        return List.<Object[]>of(
                new Object[] {PathOperation.WIN_DEVICE_DRIVE, false},
                new Object[] {PathOperation.WIN_VOLUME_GUID, false},
                new Object[] {PathOperation.WIN_DOS_VOLUME_GUID, false},
                new Object[] {PathOperation.WIN_DOS_EXTENDED_UNC, false},
                new Object[] {PathOperation.WIN_UNC, true},
                new Object[] {PathOperation.WIN_EXTENDED_UNC, true},
                new Object[] {PathOperation.WIN_EXTENDED_DRIVE, true},
                new Object[] {prefixToLowerCase.apply(PathOperation.WIN_VOLUME_GUID), false},
                new Object[] {prefixToLowerCase.apply(PathOperation.WIN_DOS_VOLUME_GUID), false},
                new Object[] {prefixToLowerCase.apply(PathOperation.WIN_DOS_EXTENDED_UNC), false},
                new Object[] {prefixToLowerCase.apply(PathOperation.WIN_EXTENDED_UNC), true}
        );
    }

    public static Collection<Object[]> testLauncherWinPathFormat() {
        return testAppRuntimeWinPathFormat().stream().map(params -> {
            return new Object[] { params[0] };
        }).toList();
    }

    /**
     * Test how it handles when the app image path contains characters that can't be
     * addressed by a single ANSI code page. Windows-specific.
     */
    @Test(ifOS = OperatingSystem.WINDOWS)
    public static void testUnicodePath() {

        var unicodeStr =
                // Hello in Russian
                "\u041F\u0440\u0438\u0432\u0435\u0442"
                // Hello in French
                + "Enchant\u00E9"
                // Hello in Japanese
                + "\u3053\u3093\u306B\u3061\u306F"
                // Thumb up emoji
                + "\uD83D\uDC4D";

        var cmd = JPackageCommand.helloAppImage()
                .useToolProvider(true)
                .ignoreFakeRuntime()
                .setArgumentValue("--name", "foo")
                .setArgumentValue("--dest", TKit.createTempDirectory(unicodeStr));

        cmd.executeAndAssertImageCreated();

        // On Windows, JLI library can't load runtime and classes from paths that can not be represented in the ACP.
        // Adjust config file to workaround this limitation.
        // The test doesn't go beyond exercising the handling of Unicode paths in jpackage's app launcher.

        final var cfgFilePath = cmd.appLauncherCfgPath(null);
        CfgFile.load(cfgFilePath)
                .add(new CfgFile()
                        .addEscapedValue("Application", "app.runtime", System.getProperty("java.home"))
                        .addEscapedValue("Application", "app.classpath", cmd.inputDir().resolve("hello.jar").toAbsolutePath().toString()))
                .save(cfgFilePath);

        HelloApp.executeLauncherAndVerifyOutput(cmd);
    }

    private static void testAppRuntime(Function<JPackageCommand, String> factory, boolean isAbsolute) {

        final var runtimeCmd = printJavaHomeApp()
                .setArgumentValue("--name", "rt")
                .setArgumentValue("--dest", TKit.createTempDirectory("runtime-app-image"));
        runtimeCmd.executeAndAssertImageCreated();

        final var appRuntime = factory.apply(runtimeCmd);

        final var cmd = printJavaHomeApp().setFakeRuntime();
        cmd.executeAndAssertImageCreated();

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

        var expectedJavaHome = appRuntime;
        if (TKit.isOSX()) {
            expectedJavaHome = runtimeCmd.appLayout().runtimeHomeDirectory().toString();
        }

        assertJavaHome(expectedJavaHome, HelloApp.configureAndExecute(0, executor));
    }

    enum AppRuntimePath implements Function<JPackageCommand, String> {
        RUNTIME {
            @Override
            public String apply(JPackageCommand cmd) {
                return cmd.appRuntimeDirectory().toString();
            }
        },
        RUNTIME_HOME {
            @Override
            public String apply(JPackageCommand cmd) {
                return cmd.appLayout().runtimeHomeDirectory().toString();
            }
        },

        ;

        static Function<JPackageCommand, String> combine(Function<JPackageCommand, String> origin, List<UnaryOperator<String>> mods) {
            return origin.andThen(TKit.reduce(mods));
        }
    }

    private static JPackageCommand printJavaHomeApp() {
        return JPackageCommand.helloAppImage(APP_DESC)
                .useToolProvider(true)
                .addArguments("--arguments", "--print-sys-prop=java.home")
                .setArgumentValue("--name", "foo")
                .ignoreFakeRuntime();
    }

    private static void assertJavaHome(Path expectedJavaHome, Executor.Result result) {
        assertJavaHome(expectedJavaHome.toString(), result);
    }

    private static void assertNoJavaHome(Executor.Result result) {
        TKit.assertTextStream(Pattern.compile("^java.home=.*$")).negate().apply(result.getOutput());
    }

    private static void assertJavaHome(String expectedJavaHome, Executor.Result result) {

        Objects.requireNonNull(expectedJavaHome);
        Objects.requireNonNull(result);

        Supplier<String> toRealPath = () -> {
            return toSupplier(Path.of(expectedJavaHome)::toRealPath).get().toString();
        };

        var expectedJavaHomeStr = switch (OperatingSystem.current()) {
            case WINDOWS -> {
                var winRealPath = WinPathFormat.detectPathFormat(expectedJavaHome).map(format -> {
                    if (!format.isSupportedByJava()) {
                        throw new IllegalArgumentException();
                    }

                    var realPath = toRealPath.get();

                    return switch (format) {
                        case EXTENDED_DRIVE -> PathOperation.WIN_EXTENDED_DRIVE.apply(realPath);
                        case EXTENDED_UNC -> WIN_EXTENDED_UNC_PREFIX + realPath.substring(2);
                        default -> realPath;
                    };
                }).orElseGet(toRealPath);

                // On Windows, the value of java.home property never ends with directory separator.
                winRealPath = winRealPath.replaceFirst("\\\\$", "");

                yield winRealPath;
            }
            default -> toRealPath.get();
        };

        TKit.assertTextStream(Pattern.compile("^java\\.home=%s$".formatted(
                Pattern.quote(expectedJavaHomeStr)), PATH_PATTERN_FLAGS)).apply(result.stdout());

    }

    private static final JavaAppDesc APP_DESC = JavaAppDesc.parse(TKit.TEST_SRC_ROOT.resolve("apps/PrintEnv.java") + "*Hello");

    private static final int PATH_PATTERN_FLAGS = TKit.isWindows() ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0;

    private static final String WIN_EXTENDED_UNC_PREFIX = "\\\\?\\UNC\\";
}
