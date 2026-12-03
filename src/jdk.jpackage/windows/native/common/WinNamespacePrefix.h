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

#ifndef WinNamespacePrefix_h
#define WinNamespacePrefix_h


#include "tstrings.h"


class NamespacePrefix {
public:
    // Based on https://learn.microsoft.com/en-us/dotnet/standard/io/file-path-formats
    enum Type {
        EMPTY,

        /* \\?\UNC\ */
        EXTENDED_UNC,

        /* \\.\UNC\ */
        EXTENDED_DOS_UNC,

        /* \\.\ */
        WIN32_DEVICE,

        /* \\?\ */
        EXTENDED_PATH,

        /* \\?\Volume{GUID}\ */
        VOLUME_GUID,

        /* \\.\Volume{GUID}\ */
        VOLUME_DOS_GUID,
    };

    NamespacePrefix(const tstring& path);

    tstring value() const {
        return theValue;
    }

    Type type() const {
        return theType;
    }

private:
    tstring theValue;
    Type theType;
};

#endif // WinNamespacePrefix_h
