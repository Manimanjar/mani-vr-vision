package com.manivr.vision;

interface IShellService {
    int exec(String command);
    String execOutput(String command);
    void destroy();
}
