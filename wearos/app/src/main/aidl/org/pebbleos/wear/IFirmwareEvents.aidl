package org.pebbleos.wear;
oneway interface IFirmwareEvents {
    void frame(long generation, boolean legacy);
    void foreground(int type, String name);
    void state(boolean ready, boolean parked, int pid, int qemuPid, String error);
    void request(int kind, int value);
    void installed(boolean success);
    void fault();
}
