/*
 * Copyright (c) 2020, 2026, Oracle and/or its affiliates. All rights reserved.
 * DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation.  Oracle designates this
 * particular file as subject to the "Classpath" exception as provided
 * by Oracle in the LICENSE file that accompanied this code.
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

#include <algorithm>
#include <iterator>
#include "app.h"
#include "AppImage.h"
#include "AppLauncher.h"
#include "CfgFile.h"
#include "ErrorHandling.h"
#include "FileUtils.h"
#include "jni.h"
#include "JvmLauncher.h"
#include "Log.h"
#include "PackageFile.h"
#include "RuntimeValidator.h"
#include "UnixSysInfo.h"


namespace {

Jvm* jvmLauncher = 0;

void launchJvm() {
    // On Mac JLI_Launch() spawns a new thread that actually starts the JVM.
    // This new thread simply re-runs launcher's main() function with
    // arguments passed into JLI_Launch() call.
    // Jvm::launch() calls JLI_Launch() triggering thread spawning.
    jvmLauncher->launch();
}

// Mimics TruncatePath() and findLastPathComponent() in java_md_macosx.m

size_t findLastPathComponent(const tstring& str, const tstring& comp) {

    auto lastPos = tstring::npos;

    for (auto pos = str.find(comp); pos != tstring::npos; pos = str.find(comp, pos + comp.size())) {
        lastPos = pos;
    }

    return lastPos;
}

tstring TruncatePath(const tstring& str) {

    for (const tstring& component : { "/bin/", "/lib/" }) {
        const auto lastPos = findLastPathComponent(str, component);
        if (lastPos != tstring::npos) {
            return str.substr(0, lastPos);
        }
    }

    return tstring();
}

void checkRuntimeSelection(const AppImage& appImage, const Jvm& jvm) {

    auto validator = RuntimeValidator()
            .outerRuntime(appImage, [](const AppImage& appImage) {
                return TruncatePath(appImage.root());
            })
            .javaDllPath("lib/libjava.dylib");

    const auto isRuntimeDynamic = FileUtils::isFileExists(
            FileUtils::mkpath() << jvm.getRuntimeRoot() << "lib/libjava.dylib");

    if (!isRuntimeDynamic) {
        validator.outerRuntimeProbeFile("lib/jvm.cfg");
    }

    validator.validate(jvm);
}

const tstring::const_pointer jvmLibNames[] = {
    _T("lib/libjli.dylib"),
    // Older versions such as JDK 11 have it in the jli subdirectory.
    _T("lib/jli/libjli.dylib")
};

bool isRuntimeDir(const tstring& path) {
    return std::any_of(std::begin(jvmLibNames), std::end(jvmLibNames), [&](const auto& name) {
        return FileUtils::isFileExists(FileUtils::mkpath() << path << name);
    });
}

void adjustRuntimePath(CfgFile& cfgFile) {

    const auto& appOptions = cfgFile.getProperties(SectionName::Application);
    const auto runtimePathProp = appOptions.find(PropertyName::runtime);

    if (runtimePathProp == appOptions.end()) {
        return;
    }

    const auto unfilteredPath = CfgFile::asString(*runtimePathProp);
    if (!FileUtils::isAbsolutePath(unfilteredPath)) {
        JP_THROW(tstrings::any()
                << "Runtime directory path \"" << unfilteredPath << "\" is not absolute.");
    }

    tstring path;
    try {
        path = FileUtils::canonicalizePath(unfilteredPath);
    } catch (const CRTError&) {
        // Bail out silently. It will fail later with appropriate error anyway.
        return;
    }

    if (isRuntimeDir(path)) {
        return;
    }

    const tstring adjustedPath = FileUtils::mkpath() << path << _T("Contents/Home");
    if (!isRuntimeDir(adjustedPath)) {
        return;
    }

    LOG_TRACE(tstrings::any()
            << "The value of the \"" << PropertyName::runtime.name()
            << "\" property found in \"" << SectionName::Application.name()
            << "\" section of launcher config file mapped from \""
            << unfilteredPath << "\" to \"" << adjustedPath << "\"");
    cfgFile.setPropertyValue(SectionName::Application, PropertyName::runtime, adjustedPath);
}

void initJvmLauncher() {
    const auto appImage = AppImage::fromAppLauncher();

    const tstring appDirPath = FileUtils::mkpath() << appImage.root()
            << _T("Contents/app");

    const PackageFile pkgFile = PackageFile::loadFromAppDir(appDirPath);

    // Create JVM launcher and save in global variable.
    AppLauncher appLauncher = AppLauncher()
        .setImageRoot(appImage.root())
        .setAppDir(appDirPath)
        .setLibEnvVariableName(_T("DYLD_LIBRARY_PATH"))
        .setDefaultRuntimePath(FileUtils::mkpath() << appImage.root()
                << _T("Contents/runtime/Contents/Home"));

    for (const auto& name : jvmLibNames) {
        appLauncher.addJvmLibName(name);
    }

    if (!pkgFile.getPackageName().empty()) {
        tstring homeDir;
        JP_TRY;
        homeDir = SysInfo::getEnvVariable("HOME");
        JP_CATCH_ALL;

        if (!homeDir.empty()) {
            appLauncher.addCfgFileLookupDir(FileUtils::mkpath()
                    << homeDir << "Library/Application Support"
                    << pkgFile.getPackageName());
        }
    }

    std::unique_ptr<CfgFile> cfgFile(appLauncher.createCfgFile());
    adjustRuntimePath(*cfgFile);

    jvmLauncher = appLauncher.setCfgFile(cfgFile.get()).createJvmLauncher();

    checkRuntimeSelection(appImage, *jvmLauncher);

    // Kick start JVM launching. The function wouldn't return!
    launchJvm();
}

} // namespace


JNIEXPORT int main(int argc, char *argv[]) {
    if (jvmLauncher) {
        // This is the call from the thread spawned by JVM.
        // Skip initialization phase as we have done this already in the first
        // call of main().
        // Besides we should ignore main() arguments because these are the
        // arguments passed into JLI_Launch() call and not the arguments with
        // which the launcher was started.
        return app::launch(std::nothrow, launchJvm);
    }

    SysInfo::argc = argc;
    SysInfo::argv = argv;
    return app::launch(std::nothrow, initJvmLauncher);
}
