"""Checks the design in docker-compose.yml: one published port, who is on which network (ADR 0007), and that
the fraud rules start in SHADOW (ADR 0008).

Arguments: the path of docker-compose.yml, and "with-ai" to check docker-compose.ai.yml, which may add one way out and the
key for fraud, and nothing else (ADR 0014).
Input: docker compose --profile '*' config --format json. With "with-ai" two of them, one after the other: first without
docker-compose.ai.yml, then with it. The input holds passwords, so this prints only the names of services, networks and
settings, port numbers and how FRAUD_MODE is written in the file. Works without starting anything, so it also protects
CI.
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


def read_all(text):
    """Every JSON document in the text, which stand one after the other."""
    found = []
    while text := text.lstrip():
        document, end = json.JSONDecoder().raw_decode(text)
        found.append(document)
        text = text[end:]
    return found


def differences(before, after, name=""):
    """The names of all settings that differ, never their values."""
    if isinstance(before, dict) and isinstance(after, dict):
        return [found for key in sorted(before.keys() | after.keys())
                for found in ([f"{name}{key}"] if (key in before) != (key in after)
                              else differences(before[key], after[key], f"{name}{key}."))]
    # The type too, because Python says that 1 == True.
    return [] if type(before) is type(after) and before == after else [name.rstrip(".")]


try:
    *earlier, config = read_all(sys.stdin.read())
except ValueError:
    earlier, config = [], {}
if len(earlier) != WITH_AI or not all(document.get("services") for document in (*earlier, config)):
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

if WITH_AI:
    allowed = {"networks.internet", "services.fraud.environment.OPENAI_API_KEY", "services.fraud.networks.internet"}
    found = set(differences(earlier[0], config))
    check(found == allowed, "docker-compose.ai.yml changes only the key and the network internet, for fraud",
          f"docker-compose.ai.yml changes too much: {', '.join(sorted(found - allowed)) or 'nothing'}, "
          f"and lacks: {', '.join(sorted(allowed - found)) or 'nothing'}")
    # Without options, such as an outside network or a fixed address. Compose always adds the name.
    options = {key for key, value in (networks.get("internet") or {}).items() if value and key != "name"}
    options |= set((services.get("fraud", {}).get("networks") or {}).get("internet") or {})
    check(not options, "the network internet has no options",
          f"the network internet has options: {', '.join(sorted(options))}")

# From the file itself, because the resolved text does not tell a default from somebody's own setting, which is allowed.
# "-" and not ":-", so that an empty setting reaches the service, which refuses it.
modes = re.findall(r"^ +FRAUD_MODE: *(.*?) *$", Path(sys.argv[1]).read_text(), re.MULTILINE)
check(modes == ["${FRAUD_MODE-SHADOW}"], "without a setting, the fraud rules start in SHADOW",
      f"FRAUD_MODE must be ${{FRAUD_MODE-SHADOW}} once in docker-compose.yml, but found: {', '.join(modes) or 'nothing'}")

sys.exit(failed)
