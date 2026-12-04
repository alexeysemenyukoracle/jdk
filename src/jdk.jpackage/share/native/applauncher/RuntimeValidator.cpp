/*
 * Copyright (c) 2026, Oracle and/or its affiliates. All rights reserved.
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

#include <cstdlib>
#include <memory>
#include "RuntimeValidator.h"
#include "ErrorHandling.h"
#include "Log.h"
#include "JvmLauncher.h"

#if defined(WINDOWS)
#include "WinNamespacePrefix.h"
#endif


namespace {

// Reads the feature version component of the value of
// the JAVA_VERSION property from the "release" file in the specified runtime.
// Throws if JAVA_VERSION is unavailable or invalid.
int readFeatureVersion(const tstring& runtimeRoot) {

    const tstring releaseFilePath = FileUtils::mkpath() << runtimeRoot << _T("release");
    std::ifstream input(releaseFilePath.c_str());
    if (!input.good()) {
        JP_THROW(CRTError::err().create(tstrings::any()
                << "Failed to open \"" << releaseFilePath << "\" file"));
    }

    std::string utf8line;
    while (std::getline(input, utf8line)) {
        const auto line = tstrings::trim(tstrings::any(utf8line).tstr(), _T(" \t\r"));
        const auto sep = line.find(_T('='));
        if (sep == tstring::npos || tstrings::trim(line.substr(0, sep)) != _T("JAVA_VERSION")) {
            continue;
        }

        auto ver = tstrings::trim(line.substr(sep + 1));
        if (ver.size() >= 3 && ver.front() == _T('"') && ver.back() == _T('"')) {
            ver = ver.substr(1, ver.size() - 2);
            const tstring legacyPrefix = _T("1.");
            if (tstrings::startsWith(ver, legacyPrefix)) {
                ver.erase(0, legacyPrefix.size());
            }

            if (!ver.empty() && ver.front() >= _T('0') && ver.front() <= _T('9')) {
                tistringstream parser(ver);
                int featureVersion = 0;
                parser >> featureVersion;
                if (parser && featureVersion > 0) {
                    const auto suffix = parser.peek();
                    if (suffix == tistream::traits_type::eof() || tstring(_T(".+-_")).find(suffix) != tstring::npos) {
                        return featureVersion;
                    }
                }
            }
        }

        JP_THROW(tstrings::any() << "Invalid JAVA_VERSION in \"" << releaseFilePath << "\" file");
    }

    if (!input.eof()) {
        JP_THROW(CRTError::err().create(tstrings::any()
                << "Reading \"" << releaseFilePath << "\" file failed"));
    }

    JP_THROW(tstrings::any() << "JAVA_VERSION not found in \"" << releaseFilePath << "\" file");
}

int readFeatureVersion(const std::nothrow_t&, const tstring& runtimeRoot) {
    JP_TRY;
    return readFeatureVersion(runtimeRoot);
    JP_CATCH_ALL;
    return -1;
}

#if defined(WINDOWS)
bool isSupportedByJava(NamespacePrefix::Type v) {
    switch (v) {
    case NamespacePrefix::EMPTY:
    case NamespacePrefix::EXTENDED_UNC:
    case NamespacePrefix::EXTENDED_PATH:
        return true;
    default:
        return false;
    }
}
#endif

} // namespace

void RuntimeValidator::validate(const Jvm& jvm) const {

    //
    // Predict the result of the JDK's GetJDKInstallRoot() and bail out if it
    // points to a runtime other than the designated one.
    //

    if (theOuterRuntime.empty() || !probeOuterRuntime()) {
        return;
    }

#if defined(WINDOWS)
    if (!isSupportedByJava(NamespacePrefix(jvm.getRuntimeRoot()).type())
            || !isSupportedByJava(NamespacePrefix(theOuterRuntime).type())) {
        JP_THROW(tstrings::any()
                << "Can't establish relationship between the potential outer runtime at \""
                << theOuterRuntime
                << "\" and designated runtime at \""
                << jvm.getRuntimeRoot()
                << "\"");
    }
#endif

    if (theCanonicalizedOuterRuntime.empty()) {
        RuntimeValidator(*this)
                .canonicalizedOuterRuntime(FileUtils::canonicalizePath(theOuterRuntime))
                .validate(jvm);
        return;
    }

    LOG_TRACE(tstrings::any() << "Examine potential outer runtime at \"" << theOuterRuntime << "\"");

    const auto runtimeRoot = FileUtils::canonicalizePath(jvm.getRuntimeRoot());

    if (FileUtils::pathEquals(theCanonicalizedOuterRuntime, runtimeRoot)) {
        // Designated runtime matches the outer runtime.
        return;
    }

    tstring_array probeOuterJDKFiles;
    probeOuterJDKFiles.push_back(outerRuntimeProbeFile());

    const auto featureVersion = readFeatureVersion(std::nothrow, jvm.getRuntimeRoot());
    tstring privateJreFile;
    if (featureVersion > 0) {
        LOG_TRACE(tstrings::any()
                << "Feature version found in \""
                << runtimeRoot << "\" runtime: "
                << featureVersion);
    }

    // The first feature version in which GetJDKInstallRoot() no longer searches
    // for a private runtime in the "jre" subdirectory.
    // The cutoff may vary by vendor and backport, and the runtime's feature
    // version may be unknown. When in doubt, check for a private runtime.

#if defined(MACOSX)
    // JDK-8343293
    enum { privateJreCheckFeatureVersion = 24 };
#else
    // JDK-8329862
    enum { privateJreCheckFeatureVersion = 23 };
#endif

    if (featureVersion < privateJreCheckFeatureVersion) {
        privateJreFile = FileUtils::mkpath() << _T("jre") << theJavaDllPath;
        probeOuterJDKFiles.push_back(privateJreFile);
    }

    for (const auto& outerFile : probeOuterJDKFiles) {
        LOG_TRACE(tstrings::any() << "Try \"" << outerFile << "\"...");
        const tstring path = FileUtils::mkpath() << theOuterRuntime << outerFile;
        if (FileUtils::isFileExists(path)) {
            if (privateJreFile == outerFile) {
                const tstring embeddedOuterRuntime = FileUtils::mkpath() << theCanonicalizedOuterRuntime << _T("jre");
                if (FileUtils::pathEquals(FileUtils::canonicalizePath(embeddedOuterRuntime), runtimeRoot)) {
                    // Designated runtime matches the outer runtime.
                    return;
                }
            }

            JP_THROW(tstrings::any()
                    << "Abort because \"" << jvm.getPath() << "\" will use \""
                    << path
                    << "\" instead of using the designated runtime");
        }
    }
}


bool RuntimeValidator::probeOuterRuntime() const {

    // Quick check if it needs to go into the full-scale outer runtime check.
    // Normally, an application image would never be placed inside a runtime,
    // so the quick probe if the potential outer runtime contains runtime-specific files
    // saves running canonicalization on paths, reading the "release file", etc.

    tstring_array probeOuterJDKFiles;
    probeOuterJDKFiles.push_back(outerRuntimeProbeFile());
    probeOuterJDKFiles.push_back(FileUtils::mkpath() << _T("jre") << theJavaDllPath);

    for (const auto& outerFile : probeOuterJDKFiles) {
        if (FileUtils::isFileExists(FileUtils::mkpath() << theOuterRuntime << outerFile)) {
            return true;
        }
    }

    return false;
}
