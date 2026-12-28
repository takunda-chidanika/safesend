"""The only file that knows the library of the AI provider. main.py loads it only if there is a key."""
import openai
from openai.types.responses import Response

from app.domain.ai_answer import ModelAnswer
from app.domain.ai_prompt import ANSWER_SCHEMA, INSTRUCTIONS
from app.enums.ai_result import AiResult

ADDRESS = "https://api.openai.com/v1"
# Part of the prompt version, see ai_prompt.py.
MODEL = "gpt-6.2-sol"
# Includes what the model thinks before it answers. A longer answer is cut off, so this also limits the cost.
MAX_OUTPUT_TOKENS = 4000
# For each step of the call, such as waiting for the answer. The caller has a limit for everything together.
STEP_SECONDS = 20
CONNECT_SECONDS = 5


class OpenAiModel:
    name = MODEL

    def __init__(self, key: str, address: str | None = None) -> None:
        timeout = openai.Timeout(STEP_SECONDS, connect=CONNECT_SECONDS)
        # The library would otherwise read an address, a proxy and account names from the environment, and follow a
        # redirect to another address.
        self._client = openai.AsyncOpenAI(
            api_key=key, base_url=address or ADDRESS, timeout=timeout, max_retries=1,
            http_client=openai.DefaultAsyncHttpxClient(timeout=timeout, trust_env=False, follow_redirects=False))
        self._client.organization = self._client.project = None
        # It has also read OPENAI_CUSTOM_HEADERS, which could replace our key. There is no public way to switch that
        # off: default_headers only adds to it, and a copy of the client reads it again. The test of the exact request
        # notices if a new version of the library changes this.
        self._client._custom_headers = {}
        # The library loads this part only when it is first used. Now, so that no payment has to wait for it later.
        self._responses = self._client.responses

    async def ask(self, question: str) -> ModelAnswer:
        try:
            # create() and not parse(): parse() raises on a text that does not fit, and then nobody can record it.
            response = await self._responses.create(
                model=MODEL, instructions=INSTRUCTIONS, input=question, max_output_tokens=MAX_OUTPUT_TOKENS,
                # Not yet proven with the real service. The provider's documentation says only that "none" is refused.
                reasoning={"effort": "low"},
                # The provider then keeps the call only in its logs against abuse, for up to 30 days.
                store=False,
                text={"format": {
                    "type": "json_schema", "name": "case_summary", "strict": True, "schema": ANSWER_SCHEMA}})
        # The text of these errors is never used: for a wrong key it can repeat a part of the key.
        except (openai.AuthenticationError, openai.PermissionDeniedError):
            return ModelAnswer(AiResult.KEY_REFUSED)
        except openai.RateLimitError:
            return ModelAnswer(AiResult.LIMIT_REACHED)
        except openai.APITimeoutError:
            return ModelAnswer(AiResult.TOO_SLOW)
        except openai.APIConnectionError:
            return ModelAnswer(AiResult.NO_CONNECTION)
        except openai.OpenAIError:
            return ModelAnswer(AiResult.PROVIDER_ERROR)
        return _answer(response)

    async def close(self) -> None:
        await self._client.close()


def _answer(response: Response) -> ModelAnswer:
    # Only the final answer. Newer models can also send remarks on the way, which have another phase.
    parts = [part for item in response.output if item.type == "message" and item.phase in (None, "final_answer")
             for part in item.content]
    refusals = [part.refusal for part in parts if part.type == "refusal"]
    text = "".join(refusals or [part.text for part in parts if part.type == "output_text"])
    reason = response.incomplete_details.reason if response.incomplete_details else None
    if refusals or reason == "content_filter":
        problem = AiResult.REFUSED
    elif response.status == "incomplete":
        problem = AiResult.CUT_OFF
    elif response.status != "completed":
        problem = AiResult.PROVIDER_ERROR
    else:
        problem = None if text else AiResult.EMPTY
    usage = response.usage
    return ModelAnswer(problem, text, usage and usage.input_tokens, usage and usage.output_tokens)
