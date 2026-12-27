"""Checks the design in docker-compose.yml: one published port, who is on which network (ADR 0007), and that
the fraud rules start in SHADOW (ADR 0008).

Argument: the path of docker-compose.yml. Input: docker compose --profile '*' config --format json. The input
holds passwords, so this prints only the names of services and networks, port numbers and how FRAUD_MODE is written
in the file. Works without starting anything, so it also protects CI.
"""
import json
import re
import sys
from pathlib import Path

NETWORKS = {
    "load-balancer": {"front"},
    "gateway-1": {"front", "services"},
    "gateway-2": {"front", "services"},
    "wallet": {"services", "data"},
    "cases": {"services", "data"},
    "keycloak": {"front", "data"},
    "fraud": {"services", "data"},
    "postgres": {"data"},
    "kafka": {"data"},
}
INTERNAL = {"services", "data"}

failed = False


def check(passed, good, problem):
    global failed
    print(f"ok   {good}" if passed else f"FAIL {problem}")
    failed = failed or not passed


try:
    config = json.load(sys.stdin)
except ValueError:
    sys.exit("FAIL docker compose config gave no readable answer")
services, networks = config.get("services", {}), config.get("networks", {})

ports = [
    (name, port.get("host_ip", "0.0.0.0"), str(port.get("published", "any")), port.get("target"))
    for name, service in services.items()
    for port in service.get("ports") or []
]
check(ports == [("load-balancer", "127.0.0.1", "8080", 8080)],
      "the only published port is 127.0.0.1:8080, of the load balancer",
      f"only the load balancer may publish a port, 127.0.0.1:8080, but found: {ports}")

for name in sorted(NETWORKS.keys() | services.keys()):
    if name not in services:
        check(False, "", f"{name} is missing")
        continue
    mode = services[name].get("network_mode")
    actual = {f"network_mode {mode}"} if mode else set(services[name].get("networks") or {})
    expected = NETWORKS.get(name)
    check(actual == expected, f"{name} is on: {', '.join(sorted(actual))}",
          f"{name} is on: {', '.join(sorted(actual)) or 'no network'}. ADR 0007 says: {', '.join(sorted(expected or [])) or 'nothing about it'}")

for name in sorted(INTERNAL):
    check(networks.get(name, {}).get("internal") is True, f"the network {name} is internal", f"the network {name} is not internal")

# From the file itself, because the resolved text does not tell a default from somebody's own setting, which is allowed.
# "-" and not ":-", so that an empty setting reaches the service, which refuses it.
modes = re.findall(r"^ +FRAUD_MODE: *(.*?) *$", Path(sys.argv[1]).read_text(), re.MULTILINE)
check(modes == ["${FRAUD_MODE-SHADOW}"], "without a setting, the fraud rules start in SHADOW",
      f"FRAUD_MODE must be ${{FRAUD_MODE-SHADOW}} once in docker-compose.yml, but found: {', '.join(modes) or 'nothing'}")

sys.exit(failed)
