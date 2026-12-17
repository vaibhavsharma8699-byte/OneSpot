package com.onespot.launcher;

interface IShizukuShellService {
    void destroy() = 16777114;
    String runCommand(in String[] cmd) = 1;
}
