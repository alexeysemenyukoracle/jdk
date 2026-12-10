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
package jdk.jpackage.test;

import java.nio.file.Path;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

public enum PathOperation implements UnaryOperator<String> {

    IDENTITY {
        @Override
        public String apply(String v) {
            return v;
        }
    },

    ABSOLUTE {
        @Override
        public String apply(String v) {
            return Path.of(v).toAbsolutePath().toString();
        }
    },

    FORWARD_SLASHES {
        @Override
        public String apply(String v) {
            return v.replace('\\', '/');
        }
    },

    SYMLINK {
        @Override
        public String apply(String v) {
            var alias = TKit.createTempDirectory("alias").resolve("a");
            return TKit.createSymlink(Path.of(v), alias, TKit::throwSkippedException).toString();
        }
    },

    WIN_EXTENDED_DRIVE {
        @Override
        public String apply(String v) {
            return WinPathFormat.EXTENDED_DRIVE.apply(Path.of(v));
        }
    },

    WIN_DEVICE_DRIVE {
        @Override
        public String apply(String v) {
            return WinPathFormat.DEVICE_DRIVE.apply(Path.of(v));
        }
    },

    WIN_UNC {
        @Override
        public String apply(String v) {
            return WinPathFormat.UNC.apply(Path.of(v));
        }
    },

    WIN_EXTENDED_UNC {
        @Override
        public String apply(String v) {
            return WinPathFormat.EXTENDED_UNC.apply(Path.of(v));
        }
    },

    WIN_DOS_EXTENDED_UNC {
        @Override
        public String apply(String v) {
            return WinPathFormat.DOS_EXTENDED_UNC.apply(Path.of(v));
        }
    },

    WIN_VOLUME_GUID {
        @Override
        public String apply(String v) {
            return WinPathFormat.VOLUME_GUID.apply(Path.of(v));
        }
    },

    WIN_DOS_VOLUME_GUID {
        @Override
        public String apply(String v) {
            return WinPathFormat.DOS_VOLUME_GUID.apply(Path.of(v));
        }
    },

    WIN_DRIVE_RELATIVE {
        @Override
        public String apply(String v) {
            var m = Pattern.compile("^([a-zA-Z]:)[\\\\/]([^\\\\/].*)?$").matcher(v);
            if (!m.find()) {
                throw new IllegalArgumentException();
            }
            return m.replaceFirst("$1$2");
        }
    },
}
