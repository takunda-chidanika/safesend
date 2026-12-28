"""Runs the 10 cases against the real AI and costs money. Start it with: python -m evaluation"""
import asyncio
import os
import sys
import time

from app.client.openai_model import MODEL, OpenAiModel
from app.config.logs import configure_logging
from app.domain.ai_prompt import PROMPT_VERSION
from app.enums.ai_result import AiResult
from app.service.impl.ai_case_summary_service_impl import AI_SECONDS
from app.service.impl.ai_summary_writer import ask_and_check
from evaluation.cases import CASES


async def run(model: OpenAiModel) -> int:
    """The exit code: 0 only if every case passes."""
    print(f"This makes {len(CASES)} calls, or up to {2 * len(CASES)} if the provider has errors. They cost money. "
          f"Model {MODEL}, prompt version {PROMPT_VERSION}.")
    passed = 0
    try:
        for name, facts in CASES.items():
            started = time.monotonic()
            checked = await ask_and_check(model, facts, asyncio.get_running_loop().time() + AI_SECONDS)
            used = checked.result is AiResult.USED
            passed += used
            print(f"{'ok  ' if used else 'FAIL'} {name}: {checked.result}, {time.monotonic() - started:.1f} seconds, "
                  f"tokens in {checked.answer.input_tokens}, out {checked.answer.output_tokens}")
    finally:
        await model.close()
    print(f"{passed} of {len(CASES)} passed.")
    return 0 if passed == len(CASES) else 1


def main() -> None:
    configure_logging()
    key = os.environ.get("OPENAI_API_KEY", "").strip()
    if not key:
        sys.exit("OPENAI_API_KEY is not set. See evaluation/README.md.")
    sys.exit(asyncio.run(run(OpenAiModel(key))))


if __name__ == "__main__":
    main()
