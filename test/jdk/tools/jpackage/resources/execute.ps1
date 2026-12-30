#
# Copyright (c) 2027, Oracle and/or its affiliates. All rights reserved.
# DO NOT ALTER OR REMOVE COPYRIGHT NOTICES OR THIS FILE HEADER.
#
# This code is free software; you can redistribute it and/or modify it
# under the terms of the GNU General Public License version 2 only, as
# published by the Free Software Foundation.
#
# This code is distributed in the hope that it will be useful, but WITHOUT
# ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
# FITNESS FOR A PARTICULAR PURPOSE.  See the GNU General Public License
# version 2 for more details (a copy is included in the LICENSE file that
# accompanied this code).
#
# You should have received a copy of the GNU General Public License version
# 2 along with this work; if not, write to the Free Software Foundation,
# Inc., 51 Franklin St, Fifth Floor, Boston, MA 02110-1301 USA.
#
# Please contact Oracle, 500 Oracle Parkway, Redwood Shores, CA 94065 USA
# or visit www.oracle.com if you need additional information or have any
# questions.
#

#
# Runs the executable specified by the given path.
# Uses the CreateProcessW WINAPI that allows execution of paths longer than MAX_PATH.
#

param (
  # Path to the executable file to run.
  [Parameter(Mandatory=$true)]
  [string]$InputExecutable,

  # Base64-encoded UTF8-encoded command-line arguments string
  # for passing as the second argument into CreateProcessW() WINAPI.
  # Must contain the executable path.
  [Parameter(Mandatory=$true)]
  [string]$CommandLineBase64,

  # Exit code in case it fails to start the process
  [Parameter(Mandatory=$true)]
  [int]$ErrorExitCode
)

# Fail fast, see https://learn.microsoft.com/en-us/powershell/module/microsoft.powershell.core/about/about_preference_variables?view=powershell-7.6#erroractionpreference
$ErrorActionPreference = 'Stop'

$ProcessLauncher = @'
using System;
using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Text;

namespace Stuff {
  public static class ProcessLauncher {

    [StructLayout(LayoutKind.Sequential)]
    struct STARTUPINFO {
      internal int cb;
      internal IntPtr lpReserved;
      internal IntPtr lpDesktop;
      internal IntPtr lpTitle;
      internal int dwX;
      internal int dwY;
      internal int dwXSize;
      internal int dwYSize;
      internal int dwXCountChars;
      internal int dwYCountChars;
      internal int dwFillAttribute;
      internal int dwFlags;
      internal short wShowWindow;
      internal short cbReserved2;
      internal IntPtr lpReserved2;
      internal IntPtr hStdInput;
      internal IntPtr hStdOutput;
      internal IntPtr hStdError;
    }

    [StructLayout(LayoutKind.Sequential)]
    struct PROCESS_INFORMATION {
      internal IntPtr hProcess;
      internal IntPtr hThread;
      internal int dwProcessId;
      internal int dwThreadId;
    }

    [DllImport("kernel32.dll", SetLastError = true)]
    static extern IntPtr GetStdHandle(int stdHandle);

    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    static extern bool CreateProcessW(
      string lpApplicationName,
      StringBuilder lpCommandLine,
      IntPtr lpProcessAttributes,
      IntPtr lpThreadAttributes,
      bool bInheritHandles,
      uint dwCreationFlags,
      IntPtr lpEnvironment,
      string lpCurrentDirectory,
      ref STARTUPINFO lpStartupInfo,
      out PROCESS_INFORMATION lpProcessInformation);

    [DllImport("kernel32.dll", SetLastError = true)]
    static extern uint WaitForSingleObject(IntPtr hHandle, uint dwMilliseconds);

    [DllImport("kernel32.dll", SetLastError = true)]
    static extern bool GetExitCodeProcess(IntPtr hProcess, out int lpExitCode);

    [DllImport("kernel32.dll", SetLastError = true)]
    static extern bool CloseHandle(IntPtr hHandle);

    public static int execute(string executable, string commandLine) {

      var startup = new STARTUPINFO {
        cb = Marshal.SizeOf(typeof(STARTUPINFO)),
        dwFlags = 0x100, // STARTF_USESTDHANDLES
        // https://learn.microsoft.com/en-us/windows/console/getstdhandle
        hStdInput = GetStdHandle(-10), // STD_INPUT_HANDLE
        hStdOutput = GetStdHandle(-11), // STD_OUTPUT_HANDLE
        hStdError = GetStdHandle(-12) // STD_ERROR_HANDLE
      };

      PROCESS_INFORMATION process;
      if (!CreateProcessW(
          // Pass the full path as lpApplicationName to avoid the MAX_PATH limit.
          // This makes this script different from the standard PowerShell Start-Process cmdlet.
          executable,
          new StringBuilder(commandLine),
          IntPtr.Zero,
          IntPtr.Zero,
          true,
          0,
          IntPtr.Zero,
          null,
          ref startup,
          out process)) {
        throw new Win32Exception(Marshal.GetLastWin32Error());
      }

      try {
        if (WaitForSingleObject(process.hProcess, uint.MaxValue) != 0) {
          throw new Win32Exception(Marshal.GetLastWin32Error());
        }

        int exitCode;
        if (!GetExitCodeProcess(process.hProcess, out exitCode)) {
          throw new Win32Exception(Marshal.GetLastWin32Error());
        }

        return exitCode;
      } finally {
        CloseHandle(process.hThread);
        CloseHandle(process.hProcess);
      }
    }
  }
}
'@

try {
  if (-not ('Stuff.ProcessLauncher' -as [type])) {
    Add-Type -TypeDefinition $ProcessLauncher
  }

  $CommandLine = [System.Text.Encoding]::UTF8.GetString([System.Convert]::FromBase64String($CommandLineBase64))

  exit [Stuff.ProcessLauncher]::execute($InputExecutable, $CommandLine)
} catch {
  [Console]::Error.WriteLine("Failed to execute [$InputExecutable]: " + $_.Exception.Message)
  exit $ErrorExitCode
}
