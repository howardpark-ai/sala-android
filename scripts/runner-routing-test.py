#!/usr/bin/env python3
"""runner-routing-test.py [WORKFLOW...]   Fails if a job could run a fork's pull request on a self-hosted runner.

Evaluates every `runs-on:` of the workflows (default: .github/workflows/*) for each kind of event. A `runs-on:` it cannot read fails.
This catches a mistake in our own edits. It is no barrier against a fork that edits the workflow: the repository's approval setting is.
"""

import json
import pathlib
import re
import sys

HERE = pathlib.Path(__file__).resolve().parent.parent
REPO = "owner/app"
FORK = "outsider/app"
HOSTED = ["ubuntu-latest"]

# name: (event, head repository of the pull request, may use our runner)
CASES = {
    "pull request from a fork": ("pull_request", FORK, False),
    "pull request whose fork was deleted": ("pull_request", None, False),
    "pull request from this repository": ("pull_request", REPO, True),
    "push": ("push", None, False),
    "manual run": ("workflow_dispatch", None, False),
}

TOKEN = re.compile(r"\s*(&&|\|\||==|!=|\(|\)|'[^']*'|fromJSON|github(?:\.[a-z_]+)+)")


def evaluate(expression, event, head):
    """The value of a GitHub expression made of the tokens above; its && and || return operands, as Python's and/or do."""
    values = {
        "github.event_name": event,
        "github.repository": REPO,
        "github.event.pull_request.head.repo.full_name": head,
    }
    python, at = [], 0
    while at < len(expression.rstrip()):
        match = TOKEN.match(expression, at)
        if not match:
            raise ValueError(f"cannot read: {expression[at:]!r}")
        token, at = match.group(1), match.end()
        if token.startswith("github."):
            token = repr(values[token])  # a name not listed here raises
        python.append({"&&": "and", "||": "or"}.get(token, token))
    return eval(" ".join(python), {"__builtins__": {}, "fromJSON": json.loads})


def labels(runs_on, event, head):
    expression = re.fullmatch(r"\$\{\{(.*)\}\}", runs_on)
    value = evaluate(expression.group(1), event, head) if expression else runs_on
    return value if isinstance(value, list) else [value]


def main(paths):
    paths = paths or sorted((HERE / ".github" / "workflows").glob("*.y*ml"))
    failures, jobs = [], 0
    for path in map(pathlib.Path, paths):
        for line in re.findall(r"^\s*runs-on:(.*)$", path.read_text(), re.M):
            jobs += 1
            runs_on = line.split(" #")[0].strip()
            for name, (event, head, ours) in CASES.items():
                try:
                    got = labels(runs_on, event, head)
                except Exception as error:
                    failures.append(f"{path.name}: {name}: {error}")
                    continue
                if not ours and got != HOSTED:
                    failures.append(f"{path.name}: {name} runs on {got}, not {HOSTED}")
    if not jobs:
        failures.append("no runs-on line found")
    for failure in failures:
        print("FAIL", failure)
    print("RESULT FAIL" if failures else f"RESULT PASS ({jobs} job, {len(CASES)} events)")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
