"""Checks that the login page has the same colours as the web app, and that its theme holds no code.

Usage: check_login_theme.py THEME.scss LOGIN_THEME_FOLDER
"""
import pathlib
import re
import sys

ALLOWED = {"login/theme.properties", "login/resources/css/safesend.css"}
SETTINGS = {"parent": "keycloak.v2", "styles": "css/styles.css css/safesend.css", "darkMode": "false"}
# All that a value may hold, besides the colours at the top. A list of what is allowed, because CSS has about 150
# colour names and several ways to load a file. A new harmless word must be added here.
VALUE = r"(?:var\(--safesend-[\w-]+\)|\d+(?:px)?|solid|underline|\s)+"

scss = pathlib.Path(sys.argv[1]).read_text()
folder = pathlib.Path(sys.argv[2])
failed = False


def check(good, problems):
    global failed
    print(f"FAIL {'; '.join(problems)}" if problems else f"ok   {good}")
    failed = failed or bool(problems)


files = {str(path.relative_to(folder)) for path in folder.rglob("*") if not path.is_dir()}
check("the login theme is one style file and its settings, without templates or scripts",
      [f"the login theme holds another file, or misses one: {name}" for name in sorted(files ^ ALLOWED)])
if files < ALLOWED:
    sys.exit(1)

lines = (folder / "login/theme.properties").read_text().splitlines()
settings = dict(line.split("=", 1) for line in lines if line.strip() and not line.startswith("#"))
check("the settings of the login theme only add the style file to Keycloak's own theme",
      [] if settings == SETTINGS else [f"theme.properties says {settings}, expected {SETTINGS}"])

css = re.sub(r"/\*.*?\*/", "", (folder / "login/resources/css/safesend.css").read_text(), flags=re.S)
values = dict(re.findall(r"^\$([\w-]+): *(#[0-9a-fA-F]{6});", scss, re.M))
app = {name: values.get(source, "").lower() for name, source in re.findall(r"--safesend-([\w-]+): *#\{\$([\w-]+)\}", scss)}
login = re.findall(r"--safesend-([\w-]+): *([^;]*);", css)
problems = [] if login and app else ["found no colours to compare"]
problems += [f"--safesend-{name} is {value}, but the app has {app.get(name) or 'no such colour'}"
             for name, value in login if value.lower() != app.get(name)]
names = {name for name, _ in login}
problems += [f"--safesend-{name} is used but not set" for name in sorted(set(re.findall(r"var\(--safesend-([\w-]+)\)", css)) - names)]
check(f"the {len(login)} colours of the login page are the colours of the web app", problems)

rest = re.sub(r"--safesend-[\w-]+: *[^;]*;", "", css)
found = [line.strip() for block in re.findall(r"\{([^{}]*)\}", rest) for line in block.split(";")
         if line.strip() and not re.fullmatch(VALUE, line.partition(":")[2], re.I)]
found += re.findall(r"@(?!media\b)[^\s;{]*", rest, re.I)
if css.count("{") != css.count("}"):
    found.append("a block that is not closed")
check("the login page uses no other colour and loads nothing else", [f"found {text}" for text in found])
sys.exit(failed)
