/*
 * Copyright (c) 2021, 2026, Oracle and/or its affiliates. All rights reserved.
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
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import jdk.internal.util.OperatingSystem;
import jdk.jpackage.test.JPackageCommand;
import jdk.jpackage.test.Annotations.Parameter;
import jdk.jpackage.test.Annotations.Test;
import jdk.jpackage.test.Executor;
import static jdk.jpackage.test.HelloApp.configureAndExecute;
import jdk.jpackage.test.TKit;

/**
 * Tests values of environment variables altered by jpackage launcher.
 */

/*
 * @test
 * @summary Tests values of environment variables altered by jpackage launcher
 * @library /test/jdk/tools/jpackage/helpers
 * @build jdk.jpackage.test.*
 * @build AppLauncherEnvTest
 * @run main/othervm -Xmx512m jdk.jpackage.test.Main
 *  --jpt-run=AppLauncherEnvTest
 */
public class AppLauncherEnvTest {

    @Test
    @Parameter("INHERITED")
    @Parameter("EXACT")
    @Parameter("SIMILAR")
    @Parameter(value = {"UPPER_CASE"}, ifOS = OperatingSystem.WINDOWS)
    @Parameter(value = {"FORWARD_SLASHES"}, ifOS = OperatingSystem.WINDOWS)
    @Parameter(value = {"UPPER_CASE_FORWARD_SLASHES"}, ifOS = OperatingSystem.WINDOWS)
    public static void test(PathEntry pathEntry) throws Exception {
        final String testAddDirProp = "jpackage.test.AppDir";

        JPackageCommand cmd = JPackageCommand
                .helloAppImage(TEST_APP_JAVA + "*Hello")
                .ignoreFakeRuntime()
                .addArguments("--java-options", "-D" + testAddDirProp
                        + "=$APPDIR");

        cmd.executeAndAssertImageCreated();

        final String envVarName = envVarName();

        var executor = new Executor()
                .saveOutput()
                .setExecutable(cmd.appLauncherPath().toAbsolutePath())
                .addArguments("--print-env-var=" + envVarName)
                .addArguments("--print-sys-prop=" + testAddDirProp)
                .addArguments("--print-sys-prop=" + "java.library.path");

        var envVarValue = Optional.ofNullable(System.getenv(envVarName)).orElse("");
        if (pathEntry != PathEntry.INHERITED) {

            var appDirPath = cmd.appLayout().appDirectory();
            if (TKit.isWindows()) {
                appDirPath = appDirPath.toAbsolutePath();
            } else {
                appDirPath = appDirPath.toRealPath();
            }

            var entry = switch (pathEntry) {
                case UPPER_CASE, UPPER_CASE_FORWARD_SLASHES -> {
                    yield appDirPath.resolveSibling(appDirPath.getFileName().toString().toUpperCase(Locale.ROOT)).toString();
                }
                case SIMILAR -> appDirPath + "-other";
                default -> appDirPath.toString();
            };

            entry = switch (pathEntry) {
                case FORWARD_SLASHES, UPPER_CASE_FORWARD_SLASHES -> entry.replace('\\', '/');
                default -> entry;
            };

            envVarValue = String.join(
                    File.pathSeparator, appDirPath + "-before", entry, appDirPath + "-after", envVarValue);

            executor.setEnvVar(envVarName, envVarValue);
        }

        List<String> output = configureAndExecute(0, executor).getOutput();

        BiFunction<Integer, String, String> getValue = (idx, name) -> {
            return  output.get(idx).substring((name + "=").length());
        };

        final String actualEnvVarValue = getValue.apply(0, envVarName);
        final String appDir = getValue.apply(1, testAddDirProp);

        final var containsAppDir = switch (pathEntry) {
            case INHERITED, SIMILAR -> false;
            default -> true;
        };
        final var expectedEnvVarValue = containsAppDir ? envVarValue : envVarValue + File.pathSeparator + appDir;

        TKit.assertTextStream(expectedEnvVarValue)
            .predicate(TKit.isLinux() ? String::endsWith : String::equals)
            .label(String.format("value of %s env variable", envVarName))
            .apply(List.of(actualEnvVarValue));

        final String javaLibraryPath = getValue.apply(2, "java.library.path");
        TKit.assertTrue(Stream.of(javaLibraryPath.split(File.pathSeparator)).anyMatch(path -> {
            return TKit.isWindows() ? path.replace('/', '\\').equalsIgnoreCase(appDir) : path.equals(appDir);
        }), "Check java.library.path system property [%s] contains app dir [%s]".formatted(javaLibraryPath, appDir));
    }

    enum PathEntry {
        INHERITED,
        EXACT,
        SIMILAR,
        UPPER_CASE,
        FORWARD_SLASHES,
        UPPER_CASE_FORWARD_SLASHES,
    }

    private static String envVarName() {
        if (TKit.isLinux()) {
            return "LD_LIBRARY_PATH";
        } else if (TKit.isWindows()) {
            return "PATH";
        } else if (TKit.isOSX()) {
            return "DYLD_LIBRARY_PATH";
        } else {
            throw new IllegalStateException();
        }
    }

    private static final Path TEST_APP_JAVA = TKit.TEST_SRC_ROOT.resolve(
            "apps/PrintEnv.java");
}
