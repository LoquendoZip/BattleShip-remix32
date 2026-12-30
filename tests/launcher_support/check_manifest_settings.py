"""Checks the settings of recomplauncher.json against the code that reads them. Usage: check_manifest_settings.py <repository>

RecompLauncher writes these keys straight into BattleShip.cfg.json, so a renamed CVar or a number of the wrong type would be
ignored by the game without any error: CVarGetFloat ignores integers and CVarGetInteger ignores decimals. The defaults, ranges
and choice names are not compared with the port menu, which only exists in the running game.
"""

import json
import re
import sys
from pathlib import Path

CVAR_ROOT = "CVars/"
SETTINGS_FILE = "{data}/BattleShip.cfg.json"
FULLSCREEN_KEY = "Window/Fullscreen/Enabled"
REMIX_TOGGLE = re.compile(r"gRemix\.Option\.T(\d+)")
REMIX_LABEL = re.compile(r"REMIX_SYM_Toggles__entry_(\w+)\s+(0x[0-9A-Fa-f]+)")
FIRST_REMIX_LABEL = "skip_results_screen"
FIRST_STAGE_LABEL = "sss_layout"
FIRST_STAGE_TOGGLE = 364
SWITCH_VALUES = {"Off": ("0", "false"), "On": ("1", "true")}
SOURCE_FOLDERS = ("port", "libultraship/include", "libultraship/src", "libultraship/cmake")
SOURCE_SUFFIXES = {".cpp", ".c", ".h", ".hpp", ".cmake"}
FLOAT_CVARS = re.compile(r"gInternalResolution|gSettings\.Audio\..*Volume|.*\.Overscan\.(Horizontal|Vertical)|.*\.(Deadzone|Range)")


def read_sources(repository: Path) -> str:
    """Joins the sources that name CVars, with the prefix macros expanded."""
    files = (path for folder in SOURCE_FOLDERS for path in (repository / folder).rglob("*") if path.suffix in SOURCE_SUFFIXES)
    text = "\n".join(path.read_text(encoding="utf-8", errors="replace") for path in files)
    text = re.sub(r'CVAR_PREFIX_ADVANCED_RESOLUTION\s*"', '"gAdvancedResolution', text)
    return re.sub(r'CVAR_(SETTING|ENHANCEMENT|CHEAT)\("', lambda m: '"g' + m[1].capitalize() + "s.", text)


def remix_labels(repository: Path) -> dict[int, str]:
    """Names each Remix toggle that is not a random music, stage or Pokemon entry by its index, which follows the RAM order."""
    symbols = REMIX_LABEL.findall((repository / "port/remix/remix_symbols.h").read_text(encoding="utf-8"))
    ordered = [label for label, _ in sorted(symbols, key=lambda symbol: int(symbol[1], 16))]
    first = ordered.index(FIRST_REMIX_LABEL)
    last = ordered.index("load_profile_music")
    stages = ordered.index(FIRST_STAGE_LABEL)
    last_stage = ordered.index("load_profile_stage")
    return dict(enumerate(ordered[first:last])) | dict(enumerate(ordered[stages:last_stage], FIRST_STAGE_TOGGLE))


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


def key_problem(key: str, values: list[str], setting_id: str, sources: str, labels: dict[int, str]) -> str | None:
    """Tells what is wrong with a key of the settings file, or None."""
    kinds = {type(json.loads(value)) for value in values}
    if key == FULLSCREEN_KEY:
        return None if kinds == {bool} else f"needs true or false, has {values}"
    if not key.startswith(CVAR_ROOT):
        return f"is outside {CVAR_ROOT}"
    cvar = key.removeprefix(CVAR_ROOT).replace("/", ".")
    toggle = REMIX_TOGGLE.fullmatch(cvar)
    if toggle:
        label = labels.get(int(toggle[1]))
        if setting_id != f"remix_{label}":
            return f"is the toggle {label}, so the id must be remix_{label}"
    elif f'"{cvar}"' not in sources:
        return f"names the CVar {cvar}, which no source mentions"
    expected = float if FLOAT_CVARS.fullmatch(cvar) else int
    return None if kinds == {expected} else f"needs {expected.__name__} values, has {values}"


def slider_problems(setting: dict) -> list[str]:
    """Lists what is wrong with the numbers of a slider."""
    slider = setting["slider"]
    problems = []
    if not slider["min"] <= float(setting["defaults"].get(slider["key"], "nan")) <= slider["max"]:
        problems.append("has a default outside its slider")
    if not 0 < slider.get("step", 0) <= slider["max"] - slider["min"]:
        problems.append("has a step that does not fit its slider")
    return problems


def condition_problems(setting: dict, writers: dict[str, dict]) -> list[str]:
    """Lists the conditions of a setting that no choice of another setting can meet."""
    return [f"needs {key} to be {value}, which no setting writes" for key, value in setting.get("when", {}).items()
            if value not in [choice["set"].get(key) for choice in writers.get(key, {}).get("choices", [])]]


def setting_problems(setting: dict, writers: dict[str, dict], sources: str, labels: dict[int, str]) -> list[str]:
    """Lists what is wrong with one setting of the manifest."""
    if ("choices" in setting) == ("slider" in setting) or "in" in setting:
        return ["must have either choices or a slider, and write to the main settings file"]
    values = written_values(setting)
    problems = [f"{key} {problem}" for key in values if (problem := key_problem(key, values[key], setting["id"], sources, labels))]
    if set(setting["defaults"]) != set(values):
        problems.append("does not give a default for each of its keys")
    if "choices" in setting and setting["defaults"] not in [choice["set"] for choice in setting["choices"]]:
        problems.append("has a default that is not one of its choices")
    for choice in setting.get("choices", []):
        if not set(choice["set"].values()) <= set(SWITCH_VALUES.get(choice["label"], choice["set"].values())):
            problems.append(f"writes {choice['set']} for {choice['label']}")
    if "slider" in setting:
        problems += slider_problems(setting)
    return problems + condition_problems(setting, writers)


def main() -> int:
    """Prints every problem of the manifest and returns the exit code."""
    repository = Path(sys.argv[1])
    manifest = json.loads((repository / "recomplauncher.json").read_text(encoding="utf-8"))
    sources = read_sources(repository)
    settings = manifest["settings"]
    labels = remix_labels(repository)
    writers = {key: setting for setting in settings for key in setting["defaults"]}
    problems = [f"{setting['id']}: {problem}" for setting in settings
                for problem in setting_problems(setting, writers, sources, labels)]
    if manifest["config"] != [{"format": "json", "file": [{"path": SETTINGS_FILE}]}]:
        problems.append(f"config: must be only {SETTINGS_FILE}, as json")
    if len(writers) != len(settings):
        problems.append("settings: two settings write the same key")
    if len({setting["id"] for setting in settings}) != len(settings):
        problems.append("settings: two settings share an id")
    print("\n".join(problems) or f"launcher settings: {len(settings)} settings use keys and types the game reads")
    return 1 if problems else 0


if __name__ == "__main__":
    sys.exit(main())
