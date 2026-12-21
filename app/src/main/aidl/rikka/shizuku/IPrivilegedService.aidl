package rikka.shizuku;

interface IPrivilegedService {
    void destroy();
    String execCommand(String command);
}
