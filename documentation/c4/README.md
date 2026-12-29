# C4 diagrams

For the one-page picture, see `documentation/system-design.png`, or the `.gif` for the moving version. It is drawn from `documentation/system-design.json`. It leaves out the gateway reading the old versus new comparison from the fraud service, and services fetching login keys.

| Diagram | Question it answers |
|---|---|
| `01-context-safesend` | Who uses it and what does it depend on? |
| `02-container-safesend` | What are the running parts and how do they talk? |
| `03-component-wallet` | What is inside the wallet service? |
| `04-suspicious-payment` | What happens when a payment needs review? |
| `05-deployment-local-demo` | Where does each part run, and what is load balanced? |

These show the planned design. The second wallet in them was not built. Update them when the code differs.

Pictures are here. Editable Excalidraw files and `model.json` are in `c4/`. Make structural changes in `model.json` and redraw, because edits made in Excalidraw do not flow back.

To keep the pictures readable, two things are not drawn: every service fetches Keycloak's signing keys to check tokens, and the load balancer appears only in the deployment view.
