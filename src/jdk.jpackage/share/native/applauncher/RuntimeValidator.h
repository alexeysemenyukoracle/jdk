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


#ifndef RuntimeValidator_h
#define RuntimeValidator_h

#include "AppImage.h"
#include "FileUtils.h"

class Jvm;

class RuntimeValidator {
public:
    RuntimeValidator& outerRuntime(const tstring& v) {
        theOuterRuntime = v;
        return *this;
    }

    RuntimeValidator& canonicalizedOuterRuntime(const tstring& v) {
        theCanonicalizedOuterRuntime = v;
        return *this;
    }

    template <class T>
    RuntimeValidator& outerRuntime(const AppImage& appImage, T appImageToOuterRuntime) {

        outerRuntime(appImageToOuterRuntime(appImage)).canonicalizedOuterRuntime(_T(""));

#if ! defined(WINDOWS)
        canonicalizedOuterRuntime(appImageToOuterRuntime(AppImage::fromAppLauncher(
                FileUtils::canonicalizePath(appImage.appLauncher()))));
#endif

        return *this;
    }

    RuntimeValidator& javaDllPath(const tstring& v) {
        theJavaDllPath = v;
        return *this;
    }

    RuntimeValidator& outerRuntimeProbeFile(const tstring& v) {
        theOuterRuntimeProbeFile = v;
        return *this;
    }

    void validate(const Jvm& jvm) const;

private:
    const tstring& outerRuntimeProbeFile() const {
        return theOuterRuntimeProbeFile.empty() ? theJavaDllPath : theOuterRuntimeProbeFile;
    }

    bool probeOuterRuntime() const;

    tstring theOuterRuntime;
    tstring theCanonicalizedOuterRuntime;
    tstring theJavaDllPath;
    tstring theOuterRuntimeProbeFile;
};

#endif // RuntimeValidator_h
