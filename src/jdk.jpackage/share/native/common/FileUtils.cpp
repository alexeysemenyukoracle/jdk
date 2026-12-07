/*
 * Copyright (c) 2020, Oracle and/or its affiliates. All rights reserved.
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

#include <memory>
#include <algorithm>
#include <cstdlib>

#include "FileUtils.h"
#include "ErrorHandling.h"
#include "jdk_util.h"

#if defined(WINDOWS)
#include "WinNamespacePrefix.h"

// Avoid the ANSI conversion performed by JDK_Canonicalize on Windows.
extern "C" WCHAR*
wcanonicalize(const WCHAR *orig_path, WCHAR *result, int size);
#else
#include <limits.h>
#endif


namespace FileUtils {

#ifdef _WIN32
const tstring::value_type pathSeparator = _T(';');
#else
const tstring::value_type pathSeparator = _T(':');
#endif

namespace {
#ifdef _WIN32
    const tstring::value_type dirSeparator = _T('\\');
    const tstring::value_type alianDirSeparator = _T('/');
#else
    const tstring::value_type dirSeparator = _T('/');
    const tstring::value_type alianDirSeparator = _T('\\');
#endif
} // namespace


bool isDirSeparator(const tstring::value_type c) {
    return (c == dirSeparator || c == alianDirSeparator);
}


tstring dirname(const tstring &path) {
    tstring::size_type pos;
    if (tstrings::endsWith(path, _T("/.")) || tstrings::endsWith(path, _T("\\."))) {
        // this method is really getparent dirname - if the path ends with "/.",
        // we need to ignore that when looking for the last "/" to find parent
        pos = (path.substr(0, path.length() - 2)).find_last_of(_T("\\/"));
    } else {
        pos = path.find_last_of(_T("\\/"));
    }

    if (pos != tstring::npos) {
        pos = path.find_last_not_of(_T("\\/"), pos); // skip trailing slashes
    }
    return pos == tstring::npos ? tstring() : path.substr(0, pos + 1);
}


tstring basename(const tstring &path) {
    const tstring::size_type pos = path.find_last_of(_T("\\/"));
    if (pos == tstring::npos) {
        return path;
    }
    return path.substr(pos + 1);
}


tstring suffix(const tstring &path) {
    const tstring::size_type pos = path.rfind(_T('.'));
    if (pos == tstring::npos) {
        return tstring();
    }
    const tstring::size_type dirSepPos = path.find_first_of(_T("\\/"),
                                                            pos + 1);
    if (dirSepPos != tstring::npos) {
        return tstring();
    }
    // test for '/..' and '..' cases
    if (pos != 0 && path[pos - 1] == _T('.')
                            && (pos == 1 || isDirSeparator(path[pos - 2]))) {
        return tstring();
    }
    return path.substr(pos);
}


tstring combinePath(const tstring& parent, const tstring& child) {
    if (parent.empty()) {
        return child;
    }
    if (child.empty()) {
        return parent;
    }

    tstring parentWOSlash = removeTrailingSlash(parent);
    // also handle the case when child contains starting slash
    bool childHasSlash = isDirSeparator(*child.begin());
    tstring childWOSlash = childHasSlash ? child.substr(1) : child;

    return parentWOSlash.append(1, dirSeparator).append(childWOSlash);
}


tstring removeTrailingSlash(const tstring& path) {
    if (path.empty()) {
        return path;
    }
    tstring::const_reverse_iterator it = path.rbegin();
    tstring::const_reverse_iterator end = path.rend();

    while (it != end && isDirSeparator(*it)) {
        ++it;
    }
    return path.substr(0, end - it);
}


#if defined(WINDOWS)
namespace {

// Mimic java.io.WinNTFileSystem.stripLongOrUNCPrefix()
tstring stripLongOrUNCPrefix(const tstring& path) {
    NamespacePrefix prefix(path);
    switch (prefix.type()) {
    case NamespacePrefix::EXTENDED_UNC:
        return tstring(_T("\\\\")) + path.substr(prefix.value().size());
    case NamespacePrefix::EXTENDED_PATH:
        return path.substr(prefix.value().size());
    case NamespacePrefix::VOLUME_GUID:
        JP_THROW(CRTError::err(EINVAL).create(tstrings::any()
                << "Failed to canonicalize \"" << path << "\""));
    default:
        return path;
    }
}

int
JDK_Canonicalize(const WCHAR *orig, WCHAR *out, int len) {

    auto result = wcanonicalize(orig, out, len);
    if (!result) {
        return -1;
    }

    if (result != out) {
        // wcanonicalize() allocated its own buffer.
        const std::unique_ptr<WCHAR, decltype(&std::free)> allocatedResult(
                result, std::free);
        auto resultLen = wcslen(result);
        if (resultLen >= len) {
            JP_THROW(tstrings::any()
                    << "wcanonicalize() returnd a string with "
                    << resultLen
                    << "characters in the internal buffer exceeding the capacity of "
                    << len
                    << "characters in the output buffer");
        }

        std::memcpy(out, result, (resultLen + 1) * sizeof(WCHAR));
    }

    return 0;
}

} // namespace
#endif

tstring canonicalizePath(const tstring& v) {

#if defined(WINDOWS)
    // Allocate large enough buffer.
    // See https://learn.microsoft.com/en-us/windows/win32/fileio/maximum-file-path-limitation
    std::vector<WCHAR> buffer(32768);

    // stripLongOrUNCPrefix() prevents wcanonicalize() from failing on extended-prefix paths.
    const auto absolutePath = stripLongOrUNCPrefix(FileUtils::toAbsolutePath(v));
#else
    std::vector<char> buffer(PATH_MAX + 1);

    const auto absolutePath = FileUtils::toAbsolutePath(v);
#endif

    errno = 0;
    const auto status = JDK_Canonicalize(
            absolutePath.c_str(), buffer.data(), static_cast<int>(buffer.size()));
    const auto errorCode = errno;
    LPCTSTR result = status == 0 ? buffer.data() : nullptr;

    if (!result) {
        JP_THROW(CRTError::err(errorCode == 0 ? EIO : errorCode).create(tstrings::any()
                << "Failed to canonicalize \"" << v << "\""));
    }

    return result;
}


#if defined(WINDOWS)
namespace {

class FilteredPath {
public:
    FilteredPath(const tstring& v): orig(v) {
        if (v.find(alianDirSeparator) != tstring::npos) {
            filtered = orig;
            std::replace(filtered.begin(), filtered.end(), alianDirSeparator, dirSeparator);
        }
    }

    operator const tstring& () const {
        return filtered.empty() ? orig : filtered;
    }

private:
    tstring filtered;
    const tstring& orig;
};

} // namespace

int comparePaths(const tstring& a, const tstring& b) {
    return tstrings::compare(FilteredPath(a), FilteredPath(b), tstrings::IGNORE_CASE);
}
#else
int comparePaths(const tstring& a, const tstring& b) {
    return tstrings::compare(a, b);
}
#endif


tstring replaceSuffix(const tstring& path, const tstring& newSuffix) {
    const tstring oldSuffix = suffix(path);
    if (oldSuffix.empty()) {
        return tstring().append(path).append(newSuffix);
    }

    return path.substr(0, path.size() - oldSuffix.size()).append(newSuffix);
}

} //  namespace FileUtils
