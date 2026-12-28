"""Checks the design in docker-compose.yml: one published port, who is on which network (ADR 0007), and that
the fraud rules start in SHADOW (ADR 0008).

Arguments: the path of docker-compose.yml, and "with-ai" if the input also contains docker-compose.ai.yml, which may
add one way out for fraud and nothing else (ADR 0014).
Input: docker compose --profile '*' config --format json. The input holds passwords, so this prints only the names of
services, networks and one setting, port numbers and how FRAUD_MODE is written in the file. Works without starting
anything, so it also protects CI.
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
WITH_AI = sys.argv[2:] == ["with-ai"]
if WITH_AI:
    NETWORKS["fraud"] = NETWORKS["fraud"] | {"internet"}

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

# Every network that is not internal is a way out, whatever its name is.
ways_out = {
    name: sorted(network for network in service.get("networks") or {}
                 if networks.get(network, {}).get("internal") is not True)
    for name, service in services.items()
}
check(ways_out.get("fraud") == (["internet"] if WITH_AI else []),
      f"fraud has {'one way out, the network internet' if WITH_AI else 'no way out'}",
      f"the ways out of fraud are: {', '.join(ways_out.get('fraud') or []) or 'none'}")
key_holders = sorted(name for name, service in services.items() if "OPENAI_API_KEY" in (service.get("environment") or {}))
check(key_holders == (["fraud"] if WITH_AI else []), f"the key of the AI goes to: {', '.join(key_holders) or 'nobody'}",
      f"the key of the AI may go only to fraud, and only with the AI, but goes to: {', '.join(key_holders) or 'nobody'}")

# From the file itself, because the resolved text does not tell a default from somebody's own setting, which is allowed.
# "-" and not ":-", so that an empty setting reaches the service, which refuses it.
modes = re.findall(r"^ +FRAUD_MODE: *(.*?) *$", Path(sys.argv[1]).read_text(), re.MULTILINE)
check(modes == ["${FRAUD_MODE-SHADOW}"], "without a setting, the fraud rules start in SHADOW",
      f"FRAUD_MODE must be ${{FRAUD_MODE-SHADOW}} once in docker-compose.yml, but found: {', '.join(modes) or 'nothing'}")

sys.exit(failed)
