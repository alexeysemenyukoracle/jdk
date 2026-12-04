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

import static jdk.jpackage.internal.util.function.ThrowingSupplier.toSupplier;
import static jdk.jpackage.test.HelloApp.configureAndExecute;
import static jdk.jpackage.test.JPackageCommand.RuntimeImageType.RUNTIME_TYPE_HELLO_APP;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import jdk.internal.util.OperatingSystem;
import jdk.jpackage.internal.util.FileUtils;
import jdk.jpackage.test.Annotations.Parameter;
import jdk.jpackage.test.Annotations.ParameterSupplier;
import jdk.jpackage.test.Annotations.Test;
import jdk.jpackage.test.CfgFile;
import jdk.jpackage.test.Executor;
import jdk.jpackage.test.JPackageCommand;
import jdk.jpackage.test.JavaTool;
import jdk.jpackage.test.PathOperation;
import jdk.jpackage.test.TKit;
import jdk.jpackage.test.WinPathFormat;
import jdk.jpackage.test.WinVirtualDrive;

/*
 * @test
 * @summary Test how jpackage's app laucher selects a runtime to run the application
 * @library /test/jdk/tools/jpackage/helpers
 * @build jdk.jpackage.test.*
 * @compile -Xlint:all -Werror RuntimeSelectionTest.java
 * @run main/othervm/timeout=2880 jdk.jpackage.test.Main
 *  --jpt-run=RuntimeSelectionTest
 */

public class RuntimeSelectionTest {

    /**
     * Test that when an application image is placed in the inside of another Java
     * runtime, its launcher uses the bundled runtime rather than the surrounding
     * one or aborts if it detects wrong runtime will be used.
     */
    @Test
    @ParameterSupplier
    public static void testParentRuntime(TestSpec spec) throws IOException {
        spec.copyWithRuntime(spec.outerRuntime().get().toRealPath()).init().validate();
    }

    /**
     * Similar to {@link #testParentRuntime(TestSpec)} but another runtime is
     * mounted at a drive's root. Windows-specific.
     */
    @Test(ifOS = OperatingSystem.WINDOWS)
    @ParameterSupplier("testParentRuntime")
    public static void testParentRuntimeInRootDir(TestSpec spec) throws IOException {
        var runtime = spec.outerRuntime().get();
        try (var drive = new WinVirtualDrive(runtime.path())) {
            spec.copyWithRuntime(runtime.copyWithPath(drive.drive())).init().validate();
        }
    }

    /**
     * Similar to {@link #testParentRuntime(TestSpec)} but another runtime is
     * located in the current working directory.
     */
    @Test
    public static void testAnotherRuntimeInWorkdir() throws IOException {
        var runtime = new Runtime(true, false,
                TKit.createTempDirectory("out").toRealPath()).toRuntimeFactory();

        TestSpec.build().outerRuntime(runtime).create().init().mutate(validator -> {
            validator.launcher().orElseThrow().setDirectory(
                    JPackageCommand.createInputRuntimeImage(RUNTIME_TYPE_HELLO_APP));
        }).validate();
    }

    /**
     * Similar to {@link #testParentRuntime(TestSpec)} but outer runtime has private jre.
     */
    @Test(ifNotOS = OperatingSystem.LINUX)
    @ParameterSupplier("testParentPrivateJre")
    public static void testParentPrivateJre(TestSpec spec) throws IOException {
        var output = spec.copyWithRuntime(spec.outerRuntime().get().toRealPath()).init().mutate(validator -> {

            if (spec.aborted() && spec.outerRuntime() == OuterRuntime.MISSING_JAVA_DLL_WITH_PRIVATE_JRE) {
                validator.outerRuntime(validator.outerRuntime().map(Path::of).orElseThrow().resolve("jre"));
            }

            validator.expectFeatureVersion(switch (spec.inputRuntime()) {
                case AUTO -> null;
                case FAKE_WITH_EMPTY_JAVA_VERSION -> -1;
                case FAKE_22, PRIVATE_JRE_22 -> 22;
                case FAKE_23, FUNCTIONAL_23, PRIVATE_JRE_23 -> 23;
                case FAKE_24, FUNCTIONAL_24 -> 24;
            });

        }).validate().output();

        if (!spec.aborted()) {
            var verifier = TKit.assertTextStream("Try \"%s\"".formatted(Path.of("jre").resolve(JAVA_DLL)));
            if (spec.appRuntime().filter(AppRuntime::isPrivateJre).isEmpty()) {
                verifier.negate();
            }
            verifier.apply(output.stderr());
        }
    }

    /**
     * Similar to {@link #testParentRuntime(TestSpec)}, but exercises
     * Windows-specific path formats for the designated and outer runtimes.
     */
    @Test(ifOS = OperatingSystem.WINDOWS)
    @ParameterSupplier
    public static void testWinPathFormat(
            UnaryOperator<String> outerRuntimeMod,
            UnaryOperator<String> appRuntimeMod,
            RuntimeValidationResult expectedResult) throws IOException {

        boolean appStarted = switch(expectedResult) {
            case PASSED, SKIPPED -> true;
            default -> false;
        };

        var runtime = createMutableRuntime().toRealPath();

        var outerRuntime = outerRuntimeMod.apply(runtime.toString());
        var designatedRuntime = appStarted ? runtime : OuterRuntime.FAKE.get().toRealPath().path();

        if (!appStarted) {
            // Add missing bits to the fake runtime.
            setReleaseVersion(designatedRuntime, Integer.toString(17));
        }

        var appRuntime = appRuntimeMod.apply(designatedRuntime.toString());

        var cmd = app().setFakeRuntime().setArgumentValue("--dest", runtime);
        cmd.executeAndAssertImageCreated();

        var cfgFilePath = cmd.appLauncherCfgPath(null);
        CfgFile.load(cfgFilePath)
                .add(new CfgFile().addEscapedValue("Application", "app.runtime", appRuntime))
                .save(cfgFilePath);

        var validationResult = new LauncherOutputValidator()
                // In case of successful app execution, don't expect a specific value of the "java.home" property to avoid
                // unrelated assertion failures: in case of UNC format, "java.home" will be set to a UNC path (\\localhost\C$\...)
                // and not to the value of the `designatedRuntime.toString()`.
                .expectJavaHome(appStarted ? null : appRuntime)
                .expectJliDllPath("%s\\%s".formatted(appRuntime, JLI_DLL))
                .expectResult(expectedResult)
                .outerRuntime(outerRuntime)
                .launcher("%s\\%s".formatted(outerRuntime, runtime.relativize(cmd.appLauncherPath())))
                .validate();

        // Validate that the app launcher successfully reads the Java version
        // from the "release" file specified with the path in the given path format.
        switch(expectedResult) {
            case RUNTIME_MISMATCH -> {
                TKit.assertNotEquals(Optional.empty(), validationResult.featureVersion(), "Check feature version reading succeeded");
            }
            case SKIPPED, UNSUPPORTED_WINDOWS_PATH, PASSED -> {
                TKit.assertEquals(Optional.empty(), validationResult.featureVersion(), "Check it didn't read feature version");
            }
        }
    }

    public static Collection<Object[]> testWinPathFormat() {

        var all = List.of(
                PathOperation.IDENTITY,
                PathOperation.WIN_EXTENDED_DRIVE,
                PathOperation.WIN_DEVICE_DRIVE,
                PathOperation.WIN_UNC,
                PathOperation.WIN_EXTENDED_UNC,
                PathOperation.WIN_VOLUME_GUID,
                PathOperation.WIN_DOS_EXTENDED_UNC,
                PathOperation.WIN_DOS_VOLUME_GUID
        );

        Predicate<PathOperation> isUnsupported = List.of(
                PathOperation.WIN_DEVICE_DRIVE,
                PathOperation.WIN_VOLUME_GUID,
                PathOperation.WIN_DOS_EXTENDED_UNC,
                PathOperation.WIN_DOS_VOLUME_GUID
        )::contains;

        var compatible = Stream.of(
                Map.entry(PathOperation.IDENTITY, PathOperation.WIN_EXTENDED_DRIVE),
                Map.entry(PathOperation.WIN_UNC, PathOperation.WIN_EXTENDED_UNC)
        ).flatMap(e -> {
            return Stream.of(
                    e,
                    Map.entry(e.getValue(), e.getKey()),
                    Map.entry(e.getKey(), e.getKey()),
                    Map.entry(e.getValue(), e.getValue()));
        }).collect(Collectors.toUnmodifiableSet());

        List<Object[]> testCases = new ArrayList<>();

        BiFunction<PathOperation, PathOperation, Stream<RuntimeValidationResult>> variants = (outerRuntimeMod, appRuntimeMod) -> {
            if (Stream.of(appRuntimeMod, outerRuntimeMod).anyMatch(isUnsupported)) {
                return Stream.of(RuntimeValidationResult.UNSUPPORTED_WINDOWS_PATH);
            } else if (!compatible.contains(Map.entry(appRuntimeMod, outerRuntimeMod))) {
                return Stream.of(RuntimeValidationResult.RUNTIME_MISMATCH);
            } else {
                return Stream.of(RuntimeValidationResult.PASSED, RuntimeValidationResult.RUNTIME_MISMATCH);
            }
        };

        all.stream().flatMap(outerRuntimeMod -> {
            return all.stream().flatMap(appRuntimeMod -> {
                if (appRuntimeMod == outerRuntimeMod && PathOperation.IDENTITY == outerRuntimeMod) {
                    // Redundant test case.
                    return Stream.empty();
                }

                return variants.apply(outerRuntimeMod, appRuntimeMod).map(v -> {
                    return new Object[] {outerRuntimeMod, appRuntimeMod, v};
                });
            });
        }).forEach(testCases::add);

        BiFunction<
                UnaryOperator<UnaryOperator<String>>,
                Predicate<PathOperation>,
                Map.Entry<UnaryOperator<UnaryOperator<String>>, Predicate<PathOperation>>
        > entry = Map::entry;

        List.of(entry.apply(v -> {
                return TKit.reduce(List.of(v, AdhocPathOperation.TO_LOWER_WIN_PREFIX));
            }, mod -> {
                return switch (mod) {
                    case WIN_EXTENDED_UNC, WIN_DOS_EXTENDED_UNC, WIN_VOLUME_GUID, WIN_DOS_VOLUME_GUID -> true;
                    default -> false;
                };
            }), entry.apply(v -> {
                return TKit.reduce(List.of(PathOperation.SYMLINK, PathOperation.ABSOLUTE, v));
            }, isUnsupported.negate().and(Predicate.not(PathOperation.IDENTITY::equals)))
        ).forEach(e -> {
            all.stream().filter(e.getValue()).flatMap(mod -> {
                return Stream.of(mod, PathOperation.IDENTITY).flatMap(anotherMod -> {
                    var a = variants.apply(anotherMod, mod).map(v -> {
                        return new Object[] {anotherMod, e.getKey().apply(mod), v};
                    });
                    var b = variants.apply(mod, anotherMod).map(v -> {
                        return new Object[] {e.getKey().apply(mod), anotherMod, v};
                    });
                    return Stream.concat(a, b);
                });
            }).forEach(testCases::add);
        });

        return testCases;
    }

    /**
     * Exercise the workaround for FileUtils::dirname("Z:\foo") in
     * checkRuntimeSelection() from WinLauncher.cpp. It will return "Z:" which is a
     * relative path. Verify that the app launcher converts it back to the absolute
     * path before feeding it to RuntimeValidator.
     */
    @Test(ifOS = OperatingSystem.WINDOWS)
    public static void testDriveRoot() throws IOException {
        var spec = TestSpec.build().appRuntime(AppRuntime.OUTER).create();
        var runtime = spec.outerRuntime().get();
        try (var drive = new WinVirtualDrive(runtime.path())) {
            var workingDir = drive.drive().toAbsolutePath().resolve("cmd");
            Files.createDirectory(workingDir);
            // Without the workaround for FileUtils::dirname("Z:\foo") in checkRuntimeSelection() from WinLauncher.cpp,
            // RuntimeValidator::validate() will canonicalize the outer runtime from "Z:" to "Z:\cmd", then
            // it will detect existing "Z:\bin\java.dll" file and abort the startup.
            //
            // With the workaround, it will canonicalize the outer runtime from "Z:\" to "Z:\",
            // detect that this is matching the designated runtime and allow the startup.
            spec.copyWithRuntime(runtime.copyWithPath(drive.drive())).init().mutate(validator -> {
                validator.launcher().orElseThrow().setDirectory(workingDir);
            }).validate();
        }
    }

    /**
     * Test that when an application image is NOT placed in another Java runtime,
     * its launcher doesn't run deep outer runtime checks. The test is intended to
     * validate that the app launcher takes a shortcut and doesn't perform deep
     * outer runtime checks in the normal setup. Placing an application image inside
     * another runtime is a corner case, and handling this uncommon situation should
     * have little impact on the app launcher execution.
     */
    @Test
    public static void testNoParentRuntime() throws IOException {

        final var cmd = app().ignoreFakeRuntime();
        cmd.executeAndAssertImageCreated();

        new LauncherOutputValidator()
                .expectResult(RuntimeValidationResult.SKIPPED)
                .expectJavaHome(cmd.appLayout().runtimeHomeDirectory().toRealPath())
                .launcher(cmd.appLauncherPath())
                .validate();
    }

    /**
     * Test that the TruncatePath() from jpackage app launcher is consistent with
     * TruncatePath() from libjli on macOS.
     */
    @Test(ifOS = OperatingSystem.MACOS)
    @Parameter({"bin", ""})
    @Parameter({"lib", ""})
    @Parameter({"bin/bin", ""})
    @Parameter({"bin/lib", ""})
    @Parameter({"lib/lib", ""})
    @Parameter({"lib/bin", "lib"})
    @Parameter({"bin/bin/bin", "bin/bin"})
    @Parameter({"lib/lib/lib", "lib/lib"})
    @Parameter({"bin/a/bin", "bin/a"})
    @Parameter({"lib/a/lib", "lib/a"})
    public static void testTruncatePath(String subdir, String expectedSubdir) throws IOException {

        // Create outer runtime mockup.
        final var root = TKit.createTempDirectory("outer-runtime").toRealPath();
        final var expectedRuntime = root.resolve(expectedSubdir);
        for (var runtimeFile : List.of(JAVA_DLL, JVM_CFG, JLI_DLL)) {
            var file = expectedRuntime.resolve(runtimeFile);
            Files.createDirectories(file.getParent());
            Files.createFile(file);
        }

        final var cmd = app()
                // Don't use JPackageCommand.setFakeRuntime() as it creates libjli.dylib in legacy
                // location (lib/jli/libjli.dylib) which LauncherOutputValidator doesn't handle.
                .setArgumentValue("--runtime-image", expectedRuntime)
                .excludeReadOnlyPathAssert(JPackageCommand.ReadOnlyPathAssert.RUNTIME_IMAGE)
                .setArgumentValue("--dest", root.resolve(subdir));
        cmd.executeAndAssertImageCreated();

        new LauncherOutputValidator()
                .expectJavaHome(cmd.appLayout().runtimeHomeDirectory())
                .expectResult(RuntimeValidationResult.RUNTIME_MISMATCH)
                .outerRuntime(expectedRuntime)
                .launcher(cmd.appLauncherPath())
                .validate();
    }

    /**
     * Test runtime selection through an app-directory junction or symlink.
     */
    @Test(ifNotOS = OperatingSystem.LINUX)
    @Parameter("false")
    @Parameter("true")
    public static void testAppJunction(boolean useOtherRuntime) throws IOException {

        final var outerRuntime = createMutableRuntime().toRealPath();
        final var otherRuntime = TKit.createTempDirectory("other-runtime").toRealPath();
        FileUtils.copyRecursive(outerRuntime, otherRuntime);

        final var appSubdir = TKit.isOSX() ? Path.of("bin") : Path.of("");
        final var cmd = app().setArgumentValue("--dest", otherRuntime.resolve(appSubdir)).setFakeRuntime();
        cmd.executeAndAssertImageCreated();

        final var appRuntime = useOtherRuntime ? otherRuntime : outerRuntime;
        final var cfgFilePath = cmd.appLauncherCfgPath(null);
        CfgFile.load(cfgFilePath)
                .add(new CfgFile().addEscapedValue("Application", "app.runtime", appRuntime.toString()))
                .save(cfgFilePath);

        final var appImage = cmd.outputBundle();
        final var link = outerRuntime.resolve(appSubdir).resolve(appImage.getFileName());

        TKit.createSymlink(appImage, link, TKit::throwSkippedException);

        // macOS resolves the app-directory symlink before selecting the outer runtime.
        final var expectedOuterRuntime = TKit.isOSX() ? otherRuntime : outerRuntime;

        new LauncherOutputValidator()
                .expectJavaHome(appRuntime)
                .expectResult(appRuntime == expectedOuterRuntime ?
                        RuntimeValidationResult.PASSED : RuntimeValidationResult.RUNTIME_MISMATCH)
                .outerRuntime(expectedOuterRuntime)
                .launcher(link.resolve(appImage.relativize(cmd.appLauncherPath())))
                .validate();
    }

    /**
     * Exercises readFeatureVersion() from RuntimeValidator.cpp.
     */
    @Test(ifNotOS = OperatingSystem.LINUX)
    @ParameterSupplier
    public static void testReadFeatureVersion(
            List<String> releaseFileContents, FeatureVersion expectedFeatureVersion) throws IOException {

        final var outerRuntime = TKit.createTempDirectory("outer-runtime").toRealPath();
        final var cmd = app()
                .setFakeRuntime()
                .setArgumentValue("--dest", TKit.isOSX() ? outerRuntime.resolve("bin") : outerRuntime);
        cmd.executeAndAssertImageCreated();

        final var runtime = cmd.appLayout().runtimeHomeDirectory();

        // Validation must abort before any of these dummy libraries are loaded.
        for (var file : List.of(outerRuntime.resolve(JAVA_DLL), runtime.resolve(JAVA_DLL), runtime.resolve(JLI_DLL))) {
            Files.createDirectories(file.getParent());
            Files.createFile(file);
        }

        final var releaseFilePath = runtime.resolve("release");

        Optional.ofNullable(releaseFileContents).ifPresent(c -> {
            TKit.createTextFile(releaseFilePath, c);
        });

        final var validator = new LauncherOutputValidator()
                .expectJavaHome(runtime)
                .expectResult(RuntimeValidationResult.RUNTIME_MISMATCH)
                .outerRuntime(outerRuntime)
                .launcher(cmd.appLauncherPath());

        if (expectedFeatureVersion.isValid()) {
            validator.expectFeatureVersion(expectedFeatureVersion.value());
        } else {
            validator.expectFeatureVersion(-1);
        }

        final var output = validator.validate().output();

        Optional.<String>ofNullable(switch (expectedFeatureVersion) {
            case RELEASE_FILE_MISSING -> "\\bFailed to open \"%s\" file\\b";
            case RELEASE_FILE_INVALID_JAVA_VERSION -> "\\bInvalid JAVA_VERSION in \"%s\" file\\b";
            case RELEASE_FILE_NO_JAVA_VERSION -> "\\bJAVA_VERSION not found in \"%s\" file\\b";
            default -> null;
        }).map(expr -> {
            int patternFlags = 0;
            if (TKit.isWindows()) {
                patternFlags += Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
            }
            return Pattern.compile(expr.formatted(Pattern.quote(releaseFilePath.toString())), patternFlags);
        }).ifPresent(pattern -> {
            TKit.assertTextStream(pattern).apply(output.stderr());
        });
    }

    enum FeatureVersion {

        FEATURE_VERSION_8,
        FEATURE_VERSION_9,
        FEATURE_VERSION_11,
        FEATURE_VERSION_17,
        FEATURE_VERSION_25,
        FEATURE_VERSION_2147483647,
        RELEASE_FILE_MISSING,
        RELEASE_FILE_NO_JAVA_VERSION,
        RELEASE_FILE_INVALID_JAVA_VERSION,
        ;

        boolean isValid() {
            return name().startsWith("FEATURE_VERSION_");
        }

        int value() {
            if (!isValid()) {
                throw new UnsupportedOperationException();
            }
            return Integer.parseInt(name().substring("FEATURE_VERSION_".length()));
        }
    }

    public static Collection<Object[]> testReadFeatureVersion() {

        return List.of(
                testCase(8, "JAVA_VERSION=\"1.8.0_471\""),
                testCase(9, "JAVA_VERSION=\"9\""),
                testCase(11, "JAVA_VERSION=\"11.0.30\""),
                testCase(17, "JAVA_VERSION=\"17.0.18+8\""),
                testCase(17, "JAVA_VERSION=\"17-ea\""),
                testCase(17, "JAVA_VERSION=\"17\""),
                testCase(25, "JAVA_VERSION=\"25+1\""),
                testCase(25, "JAVA_VERSION=\"25_1\""),
                testCase(17, " \tJAVA_VERSION \t= \t\"17.0.1\" \t\r"),
                testCase(17, "IMPLEMENTOR=\"test\"", "", "JAVA_VERSION=\"17\"", "OS_NAME=\"test\""),
                testCase(17, "JAVA_VERSION_DATE=\"2026-01-20\"", "JAVA_VERSION=\"17\""),
                testCase(FeatureVersion.FEATURE_VERSION_2147483647, "JAVA_VERSION=\"2147483647\""),
                new Object[] {null, FeatureVersion.RELEASE_FILE_MISSING},
                testCase(FeatureVersion.RELEASE_FILE_NO_JAVA_VERSION),
                testCase(FeatureVersion.RELEASE_FILE_NO_JAVA_VERSION, "IMPLEMENTOR=\"test\""),
                testCase(FeatureVersion.RELEASE_FILE_NO_JAVA_VERSION, "JAVA_VERSION_DATE=\"2026-01-20\""),
                testCase(FeatureVersion.RELEASE_FILE_NO_JAVA_VERSION, "JAVA_VERSION"),
                testCase("JAVA_VERSION="),
                testCase("JAVA_VERSION=\"\""),
                // Missing double quotes
                testCase("JAVA_VERSION=17"),
                // Missing double quotes (single quotes have no special meaning)
                testCase("JAVA_VERSION='17'"),
                // Missing closing double quote
                testCase("JAVA_VERSION=\"17"),
                // Missing opening double quote
                testCase("JAVA_VERSION=17\""),
                testCase("JAVA_VERSION=\"0\""),
                testCase("JAVA_VERSION=\"1.0.0\""),
                testCase("JAVA_VERSION=\"-1\""),
                testCase("JAVA_VERSION=\"+17\""),
                testCase("JAVA_VERSION=\" 17\""),
                testCase("JAVA_VERSION=\"17 \""),
                testCase("JAVA_VERSION=\"17foo\""),
                testCase("JAVA_VERSION=\"17/1\""),
                // Overflow
                testCase("JAVA_VERSION=\"2147483648\""),
                testCase("JAVA_VERSION=\"1.\""),
                testCase("JAVA_VERSION=\"1.x\"")
        );
    }

    private static Object[] testCase(FeatureVersion expectedFeatureVersion, String... releaseFileContents) {
        return new Object[] { List.of(releaseFileContents), Objects.requireNonNull(expectedFeatureVersion) };
    }

    private static Object[] testCase(int expectedFeatureVersion, String... releaseFileContents) {
        return testCase(
                FeatureVersion.valueOf("FEATURE_VERSION_%d".formatted(expectedFeatureVersion)), releaseFileContents);
    }

    private static Object[] testCase(String... releaseFileContents) {
        return testCase(FeatureVersion.RELEASE_FILE_INVALID_JAVA_VERSION, releaseFileContents);
    }

    /**
     * Test native FileUtils::canonicalizePath().
     * <p >
     * Can't have a dedicated gtest for FileUtils::canonicalizePath() used in the
     * jpackage app launcher; have to test it indirectly by creating the environment
     * when this function is utilized for paths other than resolving the real path
     * of the app launcher.
     */
    @Test(ifNotOS = OperatingSystem.LINUX)
    @ParameterSupplier
    public static void testCanonicalize(
            UnaryOperator<String> outerRuntimeMod, UnaryOperator<String> appRuntimeMod) throws IOException {

        var runtimeDir = Path.of(outerRuntimeMod.apply(TKit.createTempDirectory("runtime-image").toRealPath().toString()));

        createMutableRuntime(runtimeDir);

        final var cmd = app().setArgumentValue("--dest", runtimeDir).setFakeRuntime();
        cmd.executeAndAssertImageCreated();

        // The value of the "app.runtime" property must be absolute path otherwise loading of jli will fail.
        final var appRuntime = appRuntimeMod.apply(runtimeDir.toAbsolutePath().toString());

        final var cfgFilePath = cmd.appLauncherCfgPath(null);
        CfgFile.load(cfgFilePath)
                .add(new CfgFile().addEscapedValue("Application", "app.runtime", appRuntime))
                .save(cfgFilePath);

        var validationResult = new LauncherOutputValidator()
                .launcher(cmd.appLauncherPath())
                .expectResult(RuntimeValidationResult.PASSED)
                // Verify that the control flow exits RuntimeValidator::validate() after a successful comparison
                // of the outer runtime path with the runtime set in the "app.runtime" property of the configuration file.
                // These paths should be literally different but point to the same directory after
                // application of FileUtils::canonicalizePath().
                .expectFeatureVersion(-1)
                .mutate(validator -> {
                    if (TKit.isWindows()) {
                        var exec = validator.launcher().orElseThrow();

                        var launcher = exec.getExecutableAsString().orElseThrow();

                        if (launcher.length() >= WIN_MAX_PATH) {
                            //
                            // On Windows, you can't launch an executable with a path longer than MAX_PATH
                            // unless CreateProcessW() is invoked with the "lpApplicationName" parameter
                            // set to an extended path (\\?\...) and not NULL.
                            //
                            // java.lang.ProcessBuilder, cmd.exe, powershell.exe none do it.
                            // The workaround it to create a symlink pointing the runtime root
                            // to preserve libjli's outer-runtime candidate.
                            //
                            launcher = Path.of(PathOperation.SYMLINK.apply(runtimeDir.toString())).resolve(
                                    runtimeDir.relativize(Path.of(launcher))).toString();
                        }

                        launcher = WinPathFormat.detectPathFormat(appRuntime.toString()).map(format -> {
                            return switch (format) {
                                case UNC, EXTENDED_UNC -> PathOperation.WIN_UNC;
                                default -> UnaryOperator.<String>identity();
                            };
                        }).orElseGet(UnaryOperator::identity).apply(Path.of(launcher).toAbsolutePath().toString());

                        exec.setExecutable(launcher);
                    }
                })
                .validate();

        TKit.assertNotEquals(validationResult.outerRuntime().orElseThrow(), appRuntime, "Check input runtime paths mismatch");
    }

    enum AdhocPathOperation implements UnaryOperator<String> {

        ADD_DATA {
            @Override
            public String apply(String v) {
                return v + File.separator + "data";
            }
        },

        // A fixture to exercise how FileUtils::canonicalizePath() can
        // handle canonicalization of target paths with more than MAX_PATH characters.
        MAKE_ABSOLUTE_PATH_AT_LEAST_300_CHARS {
            @Override
            public String apply(String v) {

                var path = Path.of(v);

                if (!path.isAbsolute()) {
                    path = Path.of("").toAbsolutePath().relativize(
                            Path.of(apply(path.toAbsolutePath().normalize().toString())));
                } else {
                    final var limit = 300;
                    while (path.toString().length() < limit) {
                        int nameLength = Math.min(80, Math.max(1, limit - path.toString().length() - 1));
                        path = path.resolve("a".repeat(nameLength));
                    }
                }

                return path.toString();
            }
        },

        INSERT_DOT {
            @Override
            public String apply(String v) {
                var path = Path.of(v);
                return path.resolveSibling("./.").resolve(path.getFileName()).toString();
            }
        },

        INSERT_DOT_DOT {
            @Override
            public String apply(String v) {
                var path = Path.of(v);
                return path.resolve("..").resolve(path.getFileName()).toString();
            }
        },

        INSERT_DOT_DOT_NON_EXISTING {
            @Override
            public String apply(String v) {
                var path = Path.of(v);
                return path.resolveSibling("non-existing/..").resolve(path.getFileName()).toString();
            }
        },

        TO_LOWER_WIN_PREFIX {
            @Override
            public String apply(String v) {
                var m = Pattern.compile(WinPathFormat.detectPathFormat(v).map(format -> {
                    return switch (format) {
                        case EXTENDED_UNC, DOS_EXTENDED_UNC -> "UNC";
                        case VOLUME_GUID, DOS_VOLUME_GUID -> "Volume";
                        default -> null;
                    };
                }).orElseThrow(() -> {
                    return new IllegalArgumentException("Missing Windows namespace prefix in [%s]".formatted(v));
                }), Pattern.CASE_INSENSITIVE).matcher(v);

                return m.replaceFirst(Matcher.quoteReplacement(m.group().toLowerCase(Locale.ROOT)));
            }
        }
    }

    public static Collection<Object[]> testCanonicalize() {
        List<Object[]> testCases = new ArrayList<>();

        testCases.add(testCase(
                List.of(AdhocPathOperation.ADD_DATA),
                List.of(AdhocPathOperation.INSERT_DOT)));
        testCases.add(testCase(
                List.of(AdhocPathOperation.ADD_DATA),
                List.of(AdhocPathOperation.INSERT_DOT_DOT)));

        if (TKit.isWindows()) {
            testCases.add(testCase(
                    List.of(AdhocPathOperation.ADD_DATA),
                    List.of(AdhocPathOperation.INSERT_DOT_DOT_NON_EXISTING)));
        }

        testCases.add(testCase(
                List.of(AdhocPathOperation.ADD_DATA),
                List.of(PathOperation.SYMLINK, PathOperation.ABSOLUTE)));

        if (TKit.isWindows()) {
            var longPath = List.of(
                    AdhocPathOperation.ADD_DATA,
                    AdhocPathOperation.MAKE_ABSOLUTE_PATH_AT_LEAST_300_CHARS);

            testCases.add(testCase(longPath,
                    List.of(PathOperation.SYMLINK, PathOperation.ABSOLUTE)));
            testCases.add(testCase(longPath,
                    List.of(PathOperation.WIN_EXTENDED_DRIVE)));
            testCases.add(testCase(longPath,
                    List.of(PathOperation.WIN_EXTENDED_UNC)));
        }

        return testCases;
    }

    private static Object[] testCase(
            List<? extends UnaryOperator<String>> outerRuntimeMods, List<? extends UnaryOperator<String>> appRuntimeMods) {
        return new Object[] { TKit.reduce(outerRuntimeMods), TKit.reduce(appRuntimeMods) };
    }

    enum AppRuntime {
        OUTER,
        OTHER,
        EMBEDDED,
        PRIVATE_JRE,
        PRIVATE_JRE_SYMLINK,
        PRIVATE_JRE_REAL_PATH,
        ;

        boolean isPrivateJre() {
            return switch (this) {
                case PRIVATE_JRE, PRIVATE_JRE_SYMLINK, PRIVATE_JRE_REAL_PATH -> true;
                default -> false;
            };
        }
    }

    interface RuntimeSpec {

        /**
         * Returns {@code true} if the runtime will not trigger outer runtime checks in the app launcher.
         */
        boolean isIncomplete();

        /**
         * Returns {@code true} if this runtime can be used to create a runnable application image.
         */
        boolean isRunnableAppRuntime();
    }

    interface RuntimeFactory extends RuntimeSpec, Supplier<Runtime> {
    }

    record Runtime(boolean isIncomplete, boolean isRunnableAppRuntime, Path path) implements RuntimeSpec {
        Runtime {
            Objects.requireNonNull(path);
        }

        Runtime copyWithPath(Path v) {
            return new Runtime(isIncomplete, isRunnableAppRuntime, v);
        }

        Runtime toRealPath(LinkOption... options) throws IOException {
            return copyWithPath(path.toRealPath(options));
        }

        RuntimeFactory toRuntimeFactory() {
            return new RuntimeFactory() {

                @Override
                public boolean isIncomplete() {
                    return Runtime.this.isIncomplete();
                }

                @Override
                public boolean isRunnableAppRuntime() {
                    return Runtime.this.isRunnableAppRuntime();
                }

                @Override
                public Runtime get() {
                    return Runtime.this;
                }
            };
        }
    }

    enum OuterRuntime implements RuntimeFactory {
        DEFAULT {
            @Override
            public Path create() {
                return createMutableRuntime();
            }
        },
        MISSING_JAVA_DLL {
            @Override
            protected Path create() throws IOException {
                return createFakeRuntime(JLI_DLL);
            }
        },
        FAKE {
            @Override
            protected Path create() throws IOException {
                return createFakeRuntime(JAVA_DLL, JLI_DLL);
            }
        },
        MAC_LEGACY_FAKE {
            @Override
            protected Path create() throws IOException {
                return createFakeRuntime(JAVA_DLL, MAC_LEGACY_JLI_DLL);
            }
        },
        MISSING_JAVA_DLL_WITH_PRIVATE_JRE {
            @Override
            public Path create() throws IOException {
                var root = MISSING_JAVA_DLL.create();
                createMutableRuntime(root.resolve("jre"));
                return root;
            }
        },
        FAKE_WITH_PRIVATE_JRE {
            @Override
            public Path create() throws IOException {
                var root = FAKE.create();
                createMutableRuntime(root.resolve("jre"));
                return root;
            }
        },
        MISSING_JAVA_DLL_WITH_PRIVATE_JRE_SYMLINK {
            @Override
            public Path create() throws IOException {
                var root = MISSING_JAVA_DLL.create();
                TKit.createSymlink(createMutableRuntime(), root.resolve("jre"), TKit::throwSkippedException);
                return root;
            }
        },
        FAKE_WITH_PRIVATE_JRE_SYMLINK {
            @Override
            public Path create() throws IOException {
                var root = FAKE.create();
                TKit.createSymlink(createMutableRuntime(), root.resolve("jre"), TKit::throwSkippedException);
                return root;
            }
        },
        ;

        @Override
        public boolean isIncomplete() {
            return switch (this) {
                case MISSING_JAVA_DLL -> true;
                default -> false;
            };
        }

        @Override
        public boolean isRunnableAppRuntime() {
            return switch (this) {
                case DEFAULT -> true;
                default -> false;
            };
        }

        @Override
        public Runtime get() {
            try {
                return new Runtime(isIncomplete(), isRunnableAppRuntime(), create());
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }

        protected abstract Path create() throws IOException;

        private static Path createFakeRuntime(Path... runtimeFiles) throws IOException {
            var root = TKit.createTempDirectory("runtime-image");
            for (var runtimeFile : List.of(runtimeFiles)) {
                var file = root.resolve(runtimeFile);
                Files.createDirectories(file.getParent());
                Files.createFile(file);
            }
            return root;
        }
    }

    enum InputRuntime {
        AUTO,
        FAKE_22,
        FAKE_23,
        FAKE_24,
        FAKE_WITH_EMPTY_JAVA_VERSION,
        FUNCTIONAL_23,
        FUNCTIONAL_24,
        PRIVATE_JRE_22,
        PRIVATE_JRE_23,
    }

    record TestSpec(
            // Value of the "app.runtime" property in the .cfg file.
            Optional<AppRuntime> appRuntime,
            // Subdirectory in the outer runtime where jpackage should output the app image.
            Path runtimeSubdir,
            boolean aborted,
            RuntimeFactory outerRuntime,
            // Value of the "--runtime-image" option for jpackage.
            InputRuntime inputRuntime) {

        TestSpec {

            Objects.requireNonNull(appRuntime);
            Objects.requireNonNull(outerRuntime);
            Objects.requireNonNull(inputRuntime);

            if (runtimeSubdir.isAbsolute()) {
                throw new IllegalArgumentException();
            }
        }

        TestSpec copyWithRuntime(RuntimeFactory v) {
            return new TestSpec(appRuntime, runtimeSubdir, aborted, v, inputRuntime);
        }

        TestSpec copyWithRuntime(Runtime v) {
            return copyWithRuntime(v.toRuntimeFactory());
        }

        LauncherOutputValidator init() throws IOException {

            final var runtime = outerRuntime.get();
            final var runtimeDir = runtime.path();

            if (!(runtimeDir.toRealPath().equals(runtimeDir) || (TKit.isWindows() && runtimeDir.getRoot().equals(runtimeDir)))) {
                throw new IllegalArgumentException("[%s] is not a real path or a Windows drive letter".formatted(runtimeDir));
            }

            var otherRuntimeDir = appRuntime.filter(Predicate.isEqual(AppRuntime.OTHER)).map(_ -> {
                try {
                    if (!runtime.isRunnableAppRuntime() && !aborted) {
                        return JPackageCommand.createInputRuntimeImage(RUNTIME_TYPE_HELLO_APP).toRealPath();
                    } else {
                        var dir = TKit.createTempDirectory("other-runtime");
                        TKit.trace("Copy runtime in [%s] directory".formatted(dir));
                        FileUtils.copyRecursive(runtimeDir, dir);
                        return dir.toRealPath();
                    }
                } catch (IOException ex) {
                    throw new UncheckedIOException(ex);
                }
            });

            var cmd = app().setArgumentValue("--dest", runtimeDir.resolve(runtimeSubdir));
            switch (inputRuntime) {
                case AUTO -> {
                    if (appRuntime.isPresent() && !appRuntime.equals(Optional.of(AppRuntime.EMBEDDED))) {
                        cmd.setFakeRuntime();
                    } else if (!runtime.isRunnableAppRuntime() && !aborted) {
                        cmd.ignoreFakeRuntime();
                    } else {
                        cmd.excludeReadOnlyPathAssert(JPackageCommand.ReadOnlyPathAssert.RUNTIME_IMAGE);
                        cmd.setArgumentValue("--runtime-image", runtimeDir);
                    }
                }
                case FAKE_22, FAKE_23, FAKE_24 -> {
                    var inputRuntimePath = OuterRuntime.FAKE.get().path();
                    setReleaseVersion(inputRuntimePath, inputRuntime.name().substring("FAKE_".length()));
                    cmd.setArgumentValue("--runtime-image", inputRuntimePath);
                }
                case FAKE_WITH_EMPTY_JAVA_VERSION -> {
                    var inputRuntimePath = OuterRuntime.FAKE.get().path();
                    setReleaseVersion(inputRuntimePath, "");
                    cmd.setArgumentValue("--runtime-image", inputRuntimePath);
                }
                case FUNCTIONAL_23, FUNCTIONAL_24 -> {
                    var inputRuntimePath = OuterRuntime.DEFAULT.get().path();
                    setReleaseVersion(inputRuntimePath, inputRuntime.name().substring("FUNCTIONAL_".length()));
                    cmd.setArgumentValue("--runtime-image", inputRuntimePath);
                }
                case PRIVATE_JRE_22, PRIVATE_JRE_23 -> {
                    var inputRuntimePath = runtimeDir.resolve("jre");
                    setReleaseVersion(inputRuntimePath, inputRuntime.name().substring("PRIVATE_JRE_".length()));
                    cmd.setArgumentValue("--runtime-image", inputRuntimePath);
                }
            }

            Files.createDirectories(Path.of(cmd.getArgumentValue("--dest")));

            cmd.executeAndAssertImageCreated();

            var expectedJavaHome = appRuntime.map(v -> {

                var appRuntimeValue = switch (v) {
                    case EMBEDDED -> cmd.appLayout().runtimeHomeDirectory();
                    case OUTER -> runtimeDir;
                    case OTHER -> otherRuntimeDir.orElseThrow();
                    case PRIVATE_JRE -> runtimeDir.resolve("jre");
                    case PRIVATE_JRE_SYMLINK -> createSymlink(runtimeDir.resolve("jre"));
                    case PRIVATE_JRE_REAL_PATH -> toSupplier(runtimeDir.resolve("jre")::toRealPath).get();
                };

                appRuntimeValue = appRuntimeValue.toAbsolutePath();

                var cfgFilePath = cmd.appLauncherCfgPath(null);
                CfgFile.load(cfgFilePath)
                        .add(new CfgFile().addEscapedValue("Application", "app.runtime", appRuntimeValue.toString()))
                        .save(cfgFilePath);

                if (v == AppRuntime.PRIVATE_JRE_SYMLINK && TKit.isOSX() && !aborted) {
                    return runtimeDir.resolve("jre").toAbsolutePath();
                } else {
                    return appRuntimeValue;
                }
            }).orElseGet(() -> {
                return cmd.appLayout().runtimeHomeDirectory().toAbsolutePath();
            });

            return new LauncherOutputValidator()
                    .expectJavaHome(expectedJavaHome)
                    .expectResult(expectedResult())
                    .outerRuntime(runtimeDir)
                    .launcher(cmd.appLauncherPath().toAbsolutePath());
        }

        @Override
        public String toString() {
            var tokens = new ArrayList<String>();
            tokens.add("subdir=[" + runtimeSubdir + "]");
            appRuntime.ifPresent(v -> {
                tokens.add("app.runtime=" + v);
            });
            tokens.add("outer-runtime=" + outerRuntime);
            if (inputRuntime != InputRuntime.AUTO) {
                tokens.add("--runtime-image=" + inputRuntime);
            }
            if (aborted) {
                tokens.add("aborted");
            }
            return String.join("; ", tokens);
        }

        private RuntimeValidationResult expectedResult() {

            boolean expectOuterRuntimeCheck = switch (OperatingSystem.current()) {
                case WINDOWS -> runtimeSubdir.toString().isEmpty();
                case MACOS -> {
                    yield StreamSupport.stream(runtimeSubdir.spliterator(), false)
                            .map(Path::getFileName)
                            .anyMatch(List.of(Path.of("bin"), Path.of("lib"))::contains);
                    }
                default -> false;
            } && !outerRuntime.isIncomplete();

            if (aborted && expectOuterRuntimeCheck) {
                return RuntimeValidationResult.RUNTIME_MISMATCH;
            } else if (!aborted && expectOuterRuntimeCheck) {
                return RuntimeValidationResult.PASSED;
            } else {
                return RuntimeValidationResult.SKIPPED;
            }
        }

        static Builder build() {
            return new Builder();
        }

        final static class Builder {

            TestSpec create() {
                return new TestSpec(Optional.ofNullable(appRuntime), Optional.ofNullable(runtimeSubdir).orElseGet(() -> {
                    return Path.of("");
                }), aborted, deriveOuterRuntime(), Optional.ofNullable(inputRuntime).orElse(InputRuntime.AUTO));
            }

            Builder() {
            }

            Builder(Builder other) {
                appRuntime = other.appRuntime;
                runtimeSubdir = other.runtimeSubdir;
                aborted = other.aborted;
                outerRuntime = other.outerRuntime;
                inputRuntime = other.inputRuntime;
            }

            Builder appRuntime(AppRuntime v) {
                appRuntime = v;
                return this;
            }

            Builder runtimeSubdir(Path v) {
                runtimeSubdir = v;
                return this;
            }

            Builder runtimeSubdir(String v) {
                return runtimeSubdir(Optional.ofNullable(v).map(Path::of).orElse(null));
            }

            Builder runtimeSubdir(OperatingSystem os, String v) {
                if (Objects.requireNonNull(os) == OperatingSystem.current()) {
                    runtimeSubdir(v);
                }
                return this;
            }

            Builder aborted(boolean v) {
                aborted = v;
                return this;
            }

            Builder aborted() {
                return aborted(true);
            }

            Builder outerRuntime(RuntimeFactory v) {
                outerRuntime = v;
                return this;
            }

            Builder outerRuntime(OperatingSystem os, RuntimeFactory v) {
                if (Objects.requireNonNull(os) == OperatingSystem.current()) {
                    outerRuntime(v);
                }
                return this;
            }

            Builder inputRuntime(InputRuntime v) {
                inputRuntime = v;
                return this;
            }

            Builder inputRuntime(OperatingSystem os, InputRuntime v) {
                if (Objects.requireNonNull(os) == OperatingSystem.current()) {
                    inputRuntime(v);
                }
                return this;
            }

            private RuntimeFactory deriveOuterRuntime() {
                if (aborted && outerRuntime == OuterRuntime.DEFAULT) {
                    return OuterRuntime.FAKE;
                } else {
                    return outerRuntime;
                }
            }

            private AppRuntime appRuntime;
            private Path runtimeSubdir;
            private boolean aborted;
            private RuntimeFactory outerRuntime = OuterRuntime.DEFAULT;
            private InputRuntime inputRuntime;
        }
    }

    public static Collection<Object[]> testParentRuntime() {

        List<TestSpec.Builder> testCases = new ArrayList<>();

        for (var appRuntime : Stream.<Optional<AppRuntime>>concat(
                Stream.of(Optional.empty()),
                Stream.of(AppRuntime.OUTER, AppRuntime.OTHER, AppRuntime.EMBEDDED).map(Optional::of)
        ).toList()) {

            testCases.add(TestSpec.build()
                    .appRuntime(appRuntime.orElse(null))
                    .aborted(!appRuntime.equals(Optional.of(AppRuntime.OUTER)) && TKit.isWindows()));

            for (String subdir : List.of("bin", "lib", "lib/a/b/c", "bin/a/b/c")) {
                testCases.add(TestSpec.build()
                        .appRuntime(appRuntime.orElse(null))
                        .runtimeSubdir(subdir)
                        .aborted(!appRuntime.equals(Optional.of(AppRuntime.OUTER)) && TKit.isOSX()));
            }
        }

        for (var builder : testCases.stream().filter(b -> {
            return b.create().aborted();
        }).toList()) {
            testCases.add(new TestSpec.Builder(builder)
                    .outerRuntime(OuterRuntime.MISSING_JAVA_DLL)
                    .aborted(false));
        }

        if (TKit.isWindows() || TKit.isOSX()) {
            testCases.add(TestSpec.build()
                    .aborted()
                    .outerRuntime(OuterRuntime.FAKE_WITH_PRIVATE_JRE)
                    .runtimeSubdir(OperatingSystem.MACOS, "bin")
                    .inputRuntime(OperatingSystem.MACOS, InputRuntime.FAKE_24)
                    .inputRuntime(OperatingSystem.WINDOWS, InputRuntime.FAKE_23));

            testCases.add(TestSpec.build()
                    .aborted()
                    .runtimeSubdir(OperatingSystem.MACOS, "bin")
                    .outerRuntime(OuterRuntime.FAKE_WITH_PRIVATE_JRE)
                    .inputRuntime(InputRuntime.FAKE_WITH_EMPTY_JAVA_VERSION));
        }

        return testCases.stream().map(TestSpec.Builder::create).map(v -> {
            return new Object[] {v};
        }).toList();
    }

    public static Collection<Object[]> testParentPrivateJre() {

        List<TestSpec.Builder> testCases = new ArrayList<>();

        testCases.add(TestSpec.build()
                .aborted()
                .inputRuntime(OperatingSystem.WINDOWS, InputRuntime.FAKE_22)
                .inputRuntime(OperatingSystem.MACOS, InputRuntime.FAKE_23));

        testCases.add(TestSpec.build()
                .inputRuntime(OperatingSystem.WINDOWS, InputRuntime.FUNCTIONAL_23)
                .inputRuntime(OperatingSystem.MACOS, InputRuntime.FUNCTIONAL_24));

        testCases.add(TestSpec.build()
                .aborted()
                .inputRuntime(InputRuntime.FAKE_WITH_EMPTY_JAVA_VERSION));

        testCases.forEach(b -> {
            b.outerRuntime(OuterRuntime.MISSING_JAVA_DLL_WITH_PRIVATE_JRE);
        });

        for (var appRuntime : List.of(AppRuntime.PRIVATE_JRE, AppRuntime.PRIVATE_JRE_SYMLINK)) {
            for (var aborted : List.of(true, false)) {
                testCases.add(TestSpec.build()
                        .appRuntime(appRuntime)
                        .outerRuntime(aborted ?
                                OuterRuntime.FAKE_WITH_PRIVATE_JRE : OuterRuntime.MISSING_JAVA_DLL_WITH_PRIVATE_JRE)
                        .inputRuntime(OperatingSystem.WINDOWS, InputRuntime.PRIVATE_JRE_22)
                        .inputRuntime(OperatingSystem.MACOS, InputRuntime.PRIVATE_JRE_23)
                        .aborted(aborted));
            }
        }

        for (var aborted : List.of(true, false)) {
            testCases.add(TestSpec.build()
                    .aborted(aborted)
                    .appRuntime(AppRuntime.PRIVATE_JRE_REAL_PATH)
                    .outerRuntime(aborted ?
                            OuterRuntime.FAKE_WITH_PRIVATE_JRE_SYMLINK : OuterRuntime.MISSING_JAVA_DLL_WITH_PRIVATE_JRE_SYMLINK)
                    .inputRuntime(OperatingSystem.WINDOWS, InputRuntime.PRIVATE_JRE_22)
                    .inputRuntime(OperatingSystem.MACOS, InputRuntime.PRIVATE_JRE_23));
        }

        if (TKit.isOSX()) {
            testCases.forEach(b -> {
                b.runtimeSubdir("bin");
            });
        }

        return testCases.stream().map(TestSpec.Builder::create).map(v -> {
            return new Object[] {v};
        }).toList();
    }

    enum RuntimeValidationResult {
        SKIPPED,
        PASSED,
        UNSUPPORTED_WINDOWS_PATH,
        RUNTIME_MISMATCH,
    }

    private static final class LauncherOutputValidator {

        LauncherOutputValidator expectResult(RuntimeValidationResult v) {
            expectResult = v;
            return this;
        }

        LauncherOutputValidator outerRuntime(Path v) {
            return outerRuntime(Optional.ofNullable(v).map(Path::toString).orElse(null));
        }

        LauncherOutputValidator outerRuntime(String v) {
            outerRuntime = v;
            return this;
        }

        LauncherOutputValidator expectJavaHome(Path v) {
            return expectJavaHome(Optional.ofNullable(v).map(Path::toString).orElse(null));
        }

        LauncherOutputValidator expectJavaHome(String v) {
            expectJavaHome = v;
            return this;
        }

        LauncherOutputValidator expectJliDllPath(String v) {
            expectJliDllPath = v;
            return this;
        }

        LauncherOutputValidator expectFeatureVersion(Integer v) {
            expectFeatureVersion = v;
            return this;
        }

        LauncherOutputValidator launcher(String v) {
            return launcher(new Executor().setExecutable(v));
        }

        LauncherOutputValidator launcher(Path v) {
            return launcher(v.toString());
        }

        LauncherOutputValidator launcher(Executor v) {
            executorPrototype = v;
            return this;
        }

        Optional<Executor> launcher() {
            return Optional.ofNullable(executorPrototype);
        }

        Optional<String> outerRuntime() {
            return Optional.ofNullable(outerRuntime);
        }

        LauncherOutputValidator mutate(Consumer<LauncherOutputValidator> mutator) {
            mutator.accept(this);
            return this;
        }

        record Result(
                Executor.Result output,
                Optional<String> outerRuntime,
                Optional<Integer> featureVersion,
                Optional<String> javaHome) {

            Result {
                Objects.requireNonNull(output);
                Objects.requireNonNull(outerRuntime);
                Objects.requireNonNull(featureVersion);
                Objects.requireNonNull(javaHome);
            }
        }

        Result validate() {

            final var exec = WinPathFormat.mapExecutor(
                    executorPrototype.copy().saveOutput().dumpOutput().setEnvVar("JPACKAGE_DEBUG", "true"));

            final var result = configureAndExecute(expectExecutorExitCode(), exec);

            validateDoingRuntimeCheck(result, expectOuterRuntimeCheck());

            final var featureVersionFromLog = findFeatureVersionInLog(result, Optional.ofNullable(expectFeatureVersion));

            final Optional<String> effectiveOuterRuntime = Optional.ofNullable(outerRuntime).or(() -> {
                return findInLog(Pattern.compile("\\bExamine potential outer runtime at \"(.*)\"$"), result.stderr());
            });

            switch (expectResult) {
                case RUNTIME_MISMATCH -> {
                    var jliDllPath = Optional.ofNullable(expectJliDllPath).orElseGet(() -> {
                        return Path.of(expectJavaHome).resolve(JLI_DLL).toString();
                    });

                    var format = "Abort because \"%s\" will use \"%s\" instead of using the designated runtime";
                    var pattern = switch(OperatingSystem.current()) {
                        case WINDOWS -> Pattern.compile(format.formatted(
                                        jliDllPath,
                                        "%s\\%s".formatted(effectiveOuterRuntime.orElseThrow().replaceFirst("\\\\$", ""), JAVA_DLL)
                                ), Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.LITERAL);
                        case MACOS -> {
                            var isStaticRuntime = !Files.exists(Path.of(expectJavaHome).resolve(JAVA_DLL));
                            var probeFile = isStaticRuntime ? JVM_CFG : JAVA_DLL;
                            yield Pattern.compile(format.formatted(
                                            jliDllPath,
                                            "%s/%s".formatted(effectiveOuterRuntime.orElseThrow(), probeFile)
                                    ), Pattern.LITERAL);
                        }
                        default -> {
                            throw new AssertionError();
                        }
                    };

                    TKit.assertTextStream(pattern).apply(result.stderr());
                }
                case UNSUPPORTED_WINDOWS_PATH -> {
                    var format = "Can't establish relationship between the potential outer runtime at \"%s\" and designated runtime at \"%s\"";
                    TKit.assertTextStream(Pattern.compile(format.formatted(
                            Objects.requireNonNull(outerRuntime), Objects.requireNonNull(expectJavaHome)),
                            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.LITERAL)).apply(result.stderr());
                }
                default -> {
                }
            }

            if (expectExecutorExitCode() != 0) {
                TKit.assertStringListEquals(List.of(), result.stdout(), "Check stdout is empty");
            } else {
                int patternFlags = 0;
                if (TKit.isWindows()) {
                    patternFlags += Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
                }

                TKit.assertTextStream(Pattern.compile("^java.home=%s$".formatted(Optional.ofNullable(expectJavaHome).map(v -> {
                    return Pattern.quote(v.toString().replaceFirst("\\\\$", ""));
                }).orElse(".*")), patternFlags)).apply(result.stdout());
            }

            final Optional<String> javaHomeFromLog = expectExecutorExitCode() != 0 ? Optional.empty()
                    : Optional.of(findInLog(Pattern.compile("^java.home=(.*)$"), result.stdout()).orElseThrow());

            return new Result(result, effectiveOuterRuntime, featureVersionFromLog, javaHomeFromLog);
        }

        private int expectExecutorExitCode() {
            return switch (expectResult) {
                case PASSED, SKIPPED -> 0;
                default -> 1;
            };
        }

        private boolean expectOuterRuntimeCheck() {
            return switch (expectResult) {
                case PASSED, RUNTIME_MISMATCH -> true;
                default -> false;
            };
        }

        private static void validateDoingRuntimeCheck(Executor.Result result, boolean expected) {
            var verifier = TKit.assertTextStream(Pattern.compile("\\bExamine potential outer runtime\\b"));
            if (!expected) {
                verifier.negate();
            }
            verifier.apply(result.stderr());
        }

        private static Optional<Integer> findFeatureVersionInLog(Executor.Result result, Optional<Integer> expected) {
            final var featureVersionFromLog = expected.map(v -> {
                if (v < 0) {
                    TKit.assertTextStream("Feature version found in").negate().apply(result.stderr());
                    return v;
                } else {
                    TKit.assertTextStream(FEATURE_VERSION_REGEXP).apply(result.stderr());
                    return findInLog(FEATURE_VERSION_REGEXP, result.stderr()).map(Integer::valueOf).orElseThrow();
                }
            }).or(() -> {
                return findInLog(FEATURE_VERSION_REGEXP, result.stderr()).map(Integer::valueOf);
            });

            expected.ifPresent(expectFeatureVersion -> {
                TKit.assertEquals(expectFeatureVersion, featureVersionFromLog.orElseThrow(), "Check expected feature version in the log");
            });

            return featureVersionFromLog;
        }

        private static Optional<String> findInLog(Pattern pattern, List<String> log) {
            return log.stream().flatMap(str -> {
                var m = pattern.matcher(str);
                if (m.find()) {
                    return Stream.of(m.group(1));
                } else {
                    return Stream.of();
                }
            }).findFirst();
        }

        private RuntimeValidationResult expectResult;
        private String outerRuntime;
        private String expectJavaHome;
        private String expectJliDllPath;
        private Integer expectFeatureVersion;
        private Executor executorPrototype;

        private static final Pattern FEATURE_VERSION_REGEXP = Pattern.compile("\\bFeature version found in \".*\" runtime: (\\d+)$");
    }

    private static Path createMutableRuntime() {
        return createMutableRuntime(TKit.createTempDirectory("runtime-image").resolve("data"));
    }

    private static Path createMutableRuntime(Path root) {

        new Executor().setToolProvider(JavaTool.JLINK).addArguments(
                "--output", root.toString(),
                "--add-modules", "java.desktop",
                "--strip-debug",
                "--no-header-files",
                "--no-man-pages").execute();

        return root;
    }

    private static void setReleaseVersion(Path runtimeDir, String javaVersion) throws IOException {

        Objects.requireNonNull(javaVersion);

        var releaseFile = runtimeDir.resolve("release");
        if (Files.exists(releaseFile) ) {
            var pattern = Pattern.compile("^(\\s*JAVA_VERSION\\s*=\\s*\")[^\\s]+(\"\\s*)$");
            var replacement = "$1%s$2".formatted(Matcher.quoteReplacement(javaVersion));
            TKit.createTextFile(releaseFile, Files.readAllLines(releaseFile).stream().map(str -> {
                return pattern.matcher(str).replaceFirst(replacement);
            }).toList());
        } else {
            TKit.createTextFile(releaseFile, List.of("JAVA_VERSION=\"%s\"".formatted(javaVersion)));
        }
    }

    private static JPackageCommand app() {
        return JPackageCommand.helloAppImage(TKit.TEST_SRC_ROOT.resolve("apps/PrintEnv.java") + "*Hello")
                .addArguments("--arguments", "--print-sys-prop=java.home")
                .setArgumentValue("--name", "foo");
    }

    private static Path createSymlink(Path target) {
        var alias = TKit.createTempDirectory("alias").resolve("a");
        if (target.isAbsolute()) {
            alias = alias.toAbsolutePath();
        }
        return TKit.createSymlink(target, alias, TKit::throwSkippedException);
    }

    private static Path lib(String name) {
        return Path.of((OperatingSystem.isWindows() ? "%s.dll" : "lib%s.dylib").formatted(name));
    }

    private static Path jdkLib(String name) {
        return Path.of((OperatingSystem.isWindows() ? "bin/%s" : "lib/%s").formatted(lib(name)));
    }

    private static final int WIN_MAX_PATH = 260;

    private static final Path JAVA_DLL = jdkLib("java");
    private static final Path JLI_DLL = jdkLib("jli");
    private static final Path MAC_LEGACY_JLI_DLL = Path.of("lib/jli").resolve(lib("jli"));
    private static final Path JVM_CFG = Path.of("lib/jvm.cfg");
}
