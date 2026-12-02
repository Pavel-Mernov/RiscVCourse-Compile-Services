import sys


DENIED_IMPORTS = {"_socket", "ctypes", "multiprocessing", "socket", "subprocess"}
DENIED_EVENTS = ("ctypes.", "socket.", "subprocess.")


def audit(event: str, args: tuple) -> None:
    if event == "import" and args and str(args[0]).split(".", 1)[0] in DENIED_IMPORTS:
        raise PermissionError("Модуль запрещён в песочнице")
    if event.startswith(DENIED_EVENTS) or event in {"os.fork", "os.forkpty", "os.kill", "os.posix_spawn", "os.system"}:
        raise PermissionError("Операция запрещена в песочнице")


sys.addaudithook(audit)
source_path = sys.argv[1]
with open(source_path, "rb") as source_file:
    source = source_file.read()
exec(compile(source, source_path, "exec"), {"__name__": "__main__", "__file__": source_path})
