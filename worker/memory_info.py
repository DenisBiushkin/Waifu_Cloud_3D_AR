"""Определение доступной памяти машины (Linux с cgroup, macOS).

`available_memory_gb()` -> число GiB или None:
- Linux: /proc/meminfo MemAvailable (свободная память хоста);
- cgroup v2: /sys/fs/cgroup/memory.max (число, не "max") — лимит памяти
  контейнера;
- cgroup v1: /sys/fs/cgroup/memory/memory.limit_in_bytes (значения
  >= 2^60 считаются "лимита нет");
- итог: min(host, cgroup_limit), если известны оба;
- macOS (Darwin): свободная память по `vm_stat` — «Pages free» +
  «Pages inactive», размер страницы `sysctl -n hw.pagesize`.

Всё через чтение файлов и subprocess, без новых зависимостей. Любая
ошибка (файла нет, не парсится, таймаут) -> None, тихо.
"""
import platform
import subprocess

GIB = 1024.0 ** 3
V1_UNLIMITED = 2 ** 60  # cgroup v1: лимит >= 2^60 означает "нет лимита"
CGROUP_V2_MAX = "/sys/fs/cgroup/memory.max"
CGROUP_V1_LIMIT = "/sys/fs/cgroup/memory/memory.limit_in_bytes"


def _read_float_file(path):
    """Первое число из файла (float) или None, если файла нет/не парсится."""
    try:
        with open(path, "r", encoding="utf-8") as handle:
            text = handle.read().strip()
    except OSError:
        return None
    if not text:
        return None
    try:
        return float(text.split()[0])
    except ValueError:
        return None


def _linux_mem_available_gb():
    """MemAvailable из /proc/meminfo (kB -> GiB) или None."""
    try:
        with open("/proc/meminfo", "r", encoding="utf-8") as handle:
            for line in handle:
                if line.startswith("MemAvailable:"):
                    return int(line.split()[1]) / (1024.0 ** 2)
    except (OSError, ValueError, IndexError):
        pass
    return None


def _cgroup_limit_gb():
    """Лимит памяти cgroup (GiB) или None (нет лимита / не Linux).

    Сначала cgroup v2 (memory.max: число или "max"), затем cgroup v1
    (memory.limit_in_bytes; >= 2^60 — лимита нет). Аномально большие
    числа считаются "без лимита".
    """
    token = None
    try:
        with open(CGROUP_V2_MAX, "r", encoding="utf-8") as handle:
            token = handle.read().strip()
    except OSError:
        token = None
    if token:
        if token.lower() == "max":
            pass  # v2 без лимита; ниже пробуем v1 (гибридные системы)
        else:
            value = _read_float_file(CGROUP_V2_MAX)
            if value is not None:
                if value >= V1_UNLIMITED:
                    return None
                return value / GIB
    value = _read_float_file(CGROUP_V1_LIMIT)
    if value is None or value >= V1_UNLIMITED:
        return None
    return value / GIB


def _macos_mem_available_gb():
    """macOS: (Pages free + Pages inactive) * hw.pagesize, в GiB."""
    try:
        result = subprocess.run(
            ["vm_stat"],
            capture_output=True, text=True, timeout=10, check=True,
        )
    except (OSError, subprocess.SubprocessError):
        return None
    pages = {}
    for line in result.stdout.splitlines():
        parts = line.split(":")
        if len(parts) != 2:
            continue
        number = parts[1].strip().rstrip(".")
        if not number.isdigit():
            continue
        pages[parts[0].strip()] = int(number)
    free = pages.get("Pages free", 0) + pages.get("Pages inactive", 0)
    if free <= 0:
        return None
    try:
        size = subprocess.run(
            ["sysctl", "-n", "hw.pagesize"],
            capture_output=True, text=True, timeout=10, check=True,
        )
        page_size = int(size.stdout.strip())
    except (OSError, subprocess.SubprocessError, ValueError):
        return None
    if page_size <= 0:
        return None
    return free * page_size / GIB


def host_available_memory_gb():
    """Доступная память хоста (GiB): Linux /proc/meminfo, macOS vm_stat."""
    system = platform.system()
    if system == "Linux":
        return _linux_mem_available_gb()
    if system == "Darwin":
        return _macos_mem_available_gb()
    return None


def cgroup_limit_gb():
    """Лимит памяти cgroup (GiB) или None (не Linux / лимита нет)."""
    if platform.system() != "Linux":
        return None
    return _cgroup_limit_gb()


def available_memory_gb():
    """Память, доступная воркеру (GiB), или None.

    Linux: min(MemAvailable, cgroup-лимит) — в контейнере лимит меньше
    свободной памяти хоста. macOS: свободные + неактивные страницы
    vm_stat. Ошибки -> None (тихо).
    """
    host = host_available_memory_gb()
    limit = cgroup_limit_gb()
    if host is None:
        return limit
    if limit is None:
        return host
    return min(host, limit)


def _fmt(value):
    return "%.1f GiB" % value if value is not None else "None"


if __name__ == "__main__":
    host = host_available_memory_gb()
    limit = cgroup_limit_gb()
    print("host=%s cgroup=%s -> avail=%s"
          % (_fmt(host), _fmt(limit), _fmt(available_memory_gb())))
