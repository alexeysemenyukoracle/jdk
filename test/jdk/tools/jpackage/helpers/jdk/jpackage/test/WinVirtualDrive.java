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
import java.util.Objects;


public final class WinVirtualDrive implements AutoCloseable {

    public WinVirtualDrive(Path path) {

        this.mountedPath = Objects.requireNonNull(path);

        subst = new Executor().dumpOutput().setExecutable(Path.of("subst.exe"));

        drive = mount(subst, path.toString());
    }

    public Path drive() {
        return Path.of(drive);
    }

    public Path mountedPath() {
        return mountedPath;
    }

    @Override
    public void close() {
        if (!closed) {
            subst.copy().addArguments(drive, "/d").execute();
            closed = true;
        }
    }

    @Override
    public int hashCode() {
        return Objects.hash(drive, mountedPath);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj)
            return true;
        if (obj == null)
            return false;
        if (getClass() != obj.getClass())
            return false;
        WinVirtualDrive other = (WinVirtualDrive) obj;
        return Objects.equals(drive, other.drive) && Objects.equals(mountedPath, other.mountedPath);
    }

    @Override
    public String toString() {
        return "%s(%s <- [%s]%s)".formatted(getClass().getSimpleName(), drive, mountedPath, closed ? ",closed" : "");
    }

    private static String mount(Executor subst, String path) {

        // Mount the specified path on the first available drive letter.
        for (char letter = 'Z'; letter >= 'D'; letter--) {
            var candidate = letter + ":";
            if (subst.copy().addArguments(candidate, path.toString()).executeWithoutExitCodeCheck().getExitCode() == 0) {
                return candidate;
            }
        }

        throw TKit.throwSkippedException("No drive letter available");
    }

    private final String drive;
    private final Path mountedPath;
    private final Executor subst;
    private boolean closed;
}
