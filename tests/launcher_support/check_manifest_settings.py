"""Checks the settings of recomplauncher.json against the code that reads them. Usage: check_manifest_settings.py <repository>

RecompLauncher writes these keys straight into BattleShip.cfg.json, so a renamed CVar or a number of the wrong type would be
ignored by the game without any error: CVarGetFloat ignores integers and CVarGetInteger ignores decimals.
"""

import json
import re
import sys
from pathlib import Path

CVAR_ROOT = "CVars/"
SETTINGS_FILE = "{data}/BattleShip.cfg.json"
FULLSCREEN_KEY = "Window/Fullscreen/Enabled"
REMIX_TOGGLE = re.compile(r"gRemix\.Option\.T(\d+)")
REMIX_TOGGLE_COUNT = 531
SOURCE_FOLDERS = ("port", "libultraship/include", "libultraship/src", "libultraship/cmake")
SOURCE_SUFFIXES = {".cpp", ".c", ".h", ".hpp", ".cmake"}
FLOAT_CVARS = re.compile(r"gInternalResolution|gSettings\.Audio\..*Volume|.*\.Overscan\.(Horizontal|Vertical)|.*\.(Deadzone|Range)")


def read_sources(repository: Path) -> str:
    """Joins the sources that name CVars, with the prefix macros expanded."""
    files = (path for folder in SOURCE_FOLDERS for path in (repository / folder).rglob("*") if path.suffix in SOURCE_SUFFIXES)
    text = "\n".join(path.read_text(encoding="utf-8", errors="replace") for path in files)
    text = re.sub(r'CVAR_PREFIX_ADVANCED_RESOLUTION\s*"', '"gAdvancedResolution', text)
    return re.sub(r'CVAR_(SETTING|ENHANCEMENT|CHEAT)\("', lambda m: '"g' + m[1].capitalize() + "s.", text)


def written_values(setting: dict) -> dict[str, list[str]]:
    """Lists, for each key of a setting, every value the launcher can write or assume."""
    values: dict[str, list[str]] = {}
    slider = setting.get("slider")
    if slider:
        values[slider["key"]] = [slider["format"] % slider[limit] for limit in ("min", "max")]
    for choice in setting.get("choices", []):
        for key, value in choice["set"].items():
            values.setdefault(key, []).append(value)
    for key, value in setting["defaults"].items():
        values.setdefault(key, []).append(value)
    return values


def key_problem(key: str, values: list[str], sources: str) -> str | None:
    """Tells what is wrong with a key of the settings file, or None."""
    kinds = {type(json.loads(value)) for value in values}
    if key == FULLSCREEN_KEY:
        return None if kinds == {bool} else f"needs true or false, has {values}"
    if not key.startswith(CVAR_ROOT):
        return f"is outside {CVAR_ROOT}"
    cvar = key.removeprefix(CVAR_ROOT).replace("/", ".")
    toggle = REMIX_TOGGLE.fullmatch(cvar)
    if toggle:
        if int(toggle[1]) >= REMIX_TOGGLE_COUNT:
            return f"names toggle {toggle[1]}, and there are {REMIX_TOGGLE_COUNT}"
    elif f'"{cvar}"' not in sources:
        return f"names the CVar {cvar}, which no source mentions"
    expected = float if FLOAT_CVARS.fullmatch(cvar) else int
    return None if kinds == {expected} else f"needs {expected.__name__} values, has {values}"


def setting_problems(setting: dict, known_keys: set[str], sources: str) -> list[str]:
    """Lists what is wrong with one setting of the manifest."""
    values = written_values(setting)
    problems = [f"{key} {problem}" for key in values if (problem := key_problem(key, values[key], sources))]
    if set(setting["defaults"]) != set(values):
        problems.append("does not give a default for each of its keys")
    if "choices" in setting and setting["defaults"] not in [choice["set"] for choice in setting["choices"]]:
        problems.append("has a default that is not one of its choices")
    if "slider" in setting:
        slider = setting["slider"]
        default = float(setting["defaults"].get(slider["key"], "nan"))
        if not slider["min"] <= default <= slider["max"]:
            problems.append("has a default outside its slider")
    problems += [f"depends on {key}, which no setting writes" for key in setting.get("when", {}) if key not in known_keys]
    return problems


def main() -> int:
    """Prints every problem of the manifest and returns the exit code."""
    repository = Path(sys.argv[1])
    manifest = json.loads((repository / "recomplauncher.json").read_text(encoding="utf-8"))
    sources = read_sources(repository)
    settings = manifest["settings"]
    known_keys = {key for setting in settings for key in setting["defaults"]}
    problems = [f"{setting['id']}: {problem}" for setting in settings
                for problem in setting_problems(setting, known_keys, sources)]
    if [place["path"] for place in manifest["config"][0]["file"]] != [SETTINGS_FILE]:
        problems.append(f"config: the settings file is not {SETTINGS_FILE}")
    if len({setting["id"] for setting in settings}) != len(settings):
        problems.append("settings: two settings share an id")
    print("\n".join(problems) or f"launcher settings: {len(settings)} settings match the code")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
