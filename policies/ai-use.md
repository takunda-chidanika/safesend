# AI use policy

## AI in the product

1. The AI writes case summaries. It never scores, approves, blocks or changes a payment.
2. A person makes every decision on a reviewed case and records a reason.
3. The screen labels AI text as AI-written and possibly wrong, and shows the rules that fired beside it.
4. Send only the amount, score, rule names and history totals.
5. Treat case text as data. It can never give the AI instructions.
6. Record the model, prompt version, input, output and time for each call.
7. Run the fixed evaluation set before changing a model or prompt. Do not release a worse result.
8. If the AI fails, show the plain summary. Payments never wait for it.
9. Use a provider only after checking its terms on data storage and training.

## AI that writes code

1. Coding agents follow `CLAUDE.md` and use a limited token.
2. The agent that wrote a change does not review it.
3. No agent approves a high-risk change, lowers its risk or edits its own rules.
4. Agents never receive secrets, real data, or code that belongs to someone else.
5. The person who approves a change is responsible for it and must understand it.
