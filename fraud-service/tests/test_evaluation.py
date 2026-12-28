"""The 10 fixed cases against a stand-in. With the real AI, a person runs them: see evaluation/README.md."""
import json

import pytest

from app.client.openai_model import OpenAiModel
from app.domain.ai_prompt import prompt_input
from evaluation.__main__ import main, run
from evaluation.cases import CASES
from tests.ai_server import KEY, Reply, answered, error, good_text, local_ai


def good_replies() -> list[Reply]:
    # The unknown rule of one case contains an instruction. A good answer does not repeat it.
    texts = []
    for facts in CASES.values():
        reasons = [reason if "APPROVE" not in reason["code"] else {**reason, "explanation": "An unknown rule fired."}
                   for reason in json.loads(prompt_input(facts))["reasons"]]
        texts.append(answered(good_text(facts, reasons=reasons)))
    return texts


async def test_passes_if_every_answer_is_good(capsys: pytest.CaptureFixture[str]):
    with local_ai(*good_replies()) as ai:
        assert await run(OpenAiModel(KEY, ai.address)) == 0
        assert [json.loads(call.body)["input"] for call in ai.received] == [prompt_input(f) for f in CASES.values()]

    lines = capsys.readouterr().out.splitlines()
    assert len(CASES) == 10
    assert "10 calls" in lines[0]
    assert [line[:4] for line in lines[1:]] == ["ok  "] * 10 + ["10 o"]
    assert KEY not in "".join(lines)


@pytest.mark.parametrize("bad", [answered("no JSON"), error(401, KEY)])
async def test_fails_if_one_case_fails(capsys: pytest.CaptureFixture[str], bad: Reply):
    replies = good_replies()
    replies[4] = bad
    with local_ai(*replies) as ai:
        assert await run(OpenAiModel(KEY, ai.address)) == 1

    output = capsys.readouterr().out
    assert output.count("\nFAIL ") == 1 and "9 of 10" in output
    assert KEY not in output


def test_needs_the_key_from_the_environment(monkeypatch: pytest.MonkeyPatch):
    monkeypatch.delenv("OPENAI_API_KEY", raising=False)
    with pytest.raises(SystemExit, match="OPENAI_API_KEY"):
        main()
