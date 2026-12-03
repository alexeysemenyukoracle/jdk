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

#include <algorithm>

#include "WinNamespacePrefix.h"


namespace {

bool isValidUncPath(const tstring& path, size_t offset) {

    const auto serverEnd = path.find(_T('\\'), offset);
    if (serverEnd == offset || serverEnd == tstring::npos) {
        return false;
    }

    const auto shareStart = serverEnd + 1;
    if (shareStart == path.size() || path[shareStart] == _T('\\')) {
        return false;
    }

    return true;
}

size_t findVolumeGuidEnd(const tstring& path, size_t offset) {

    const tstring format(_T("xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx}\\"));
    const tstring hexDigits(_T("0123456789abcdefABCDEF"));

    if (path.size() < (offset + format.size())) {
        return tstring::npos;
    }

     const auto matched = std::equal(
            format.begin(),
            format.end(),
            path.begin() + offset,
            [&hexDigits](const tstring::value_type format, const tstring::value_type value) {
                if (format == _T('x')) {
                    return hexDigits.find(value) != tstring::npos;
                } else {
                    return format == value;
                }
            });

    if (matched) {
        return offset + format.size();
    } else {
        return tstring::npos;
    }
}

} // namespace

NamespacePrefix::NamespacePrefix(const tstring& path): theType(EMPTY) {

    do {
        theType = EXTENDED_UNC;
        theValue = _T("\\\\?\\UNC\\");
        if (tstrings::startsWith(path, theValue, tstrings::IGNORE_CASE)) {
            if (isValidUncPath(path, theValue.size())) {
                theValue = path.substr(0, theValue.size());
                break;
            }
        }

        theType = EXTENDED_DOS_UNC;
        theValue = _T("\\\\.\\UNC\\");
        if (tstrings::startsWith(path, theValue, tstrings::IGNORE_CASE)) {
            if (isValidUncPath(path, theValue.size())) {
                theValue = path.substr(0, theValue.size());
                break;
            }
        }

        theType = VOLUME_GUID;
        theValue = _T("\\\\?\\Volume{");
        if (tstrings::startsWith(path, theValue, tstrings::IGNORE_CASE)) {
            const auto pos = findVolumeGuidEnd(path, theValue.size());
            if (pos != tstring::npos) {
                theValue = path.substr(0, pos);
                break;
            }
        }

        theType = VOLUME_DOS_GUID;
        theValue = _T("\\\\.\\Volume{");
        if (tstrings::startsWith(path, theValue, tstrings::IGNORE_CASE)) {
            const auto pos = findVolumeGuidEnd(path, theValue.size());
            if (pos != tstring::npos) {
                theValue = path.substr(0, pos);
                break;
            }
        }

        theType = EXTENDED_PATH;
        theValue = _T("\\\\?\\");
        if (tstrings::startsWith(path, theValue)) {
            break;
        }

        theType = WIN32_DEVICE;
        theValue = _T("\\\\.\\");
        if (tstrings::startsWith(path, theValue)) {
            break;
        }

        theType = EMPTY;
        theValue = tstring();
    } while (false);
}
