# Design docs

- `Galvanizer_System_Design_v0.pdf`: system design v0 (2026-11-29), covering scope, decisions, pipeline, integration, mapper tiers, screens, multi-step, quality, workflow, size and next steps.
- `Galvanizer_Command_Bar_Screens.pdf`: the six command bar states (entry, preview/confirm, unsure, no match, result/undo, plan failure).

## Where v0 differs from the spike (as of 2026-11-29)

These are decisions and measurements made after v0 was written, or not included in it. The PDFs are unchanged.

| Topic | v0 says | Spike now |
|---|---|---|
| Undo | Undo for single actions; one Undo for a whole plan; plan failure shows "Keep step 1 / Undo all" | **No undo anywhere** (2026-11-28): other apps' APIs have no undo. Result state shows the result only. |
| Plan failure rule | Undecided | Dry run on a copy of the state first: if any step fails, nothing runs ("Step N can't be done: … Nothing was run."). At run time each step is re-checked; the first one that can't be done stops the plan, and the message lists ✓ done, ✗ failed, – not run. |
| Plan preview | One preview, plus a separate confirm for destructive steps (proposed) | One confirm for the whole plan (built). There is no separate destructive confirm yet. |
| Plan format | Open | `call;call[;call]`, max 3 steps. "it"/"that" is bound in code to the previous step's task. Steps that add a task use placeholder id −n. |
| Multi-step training | On hold | v2 data prepared (226 train / 34 dev multi-step rows). Waiting on the Kaggle run (backends C4q4/C4q4k). |
| Hinglish | Open question | Out of scope. |
| Availability by screen | Decided | Not built in the spike yet (single screen). |
| Tuned SmolLM2 q4_0, easy set | "not run"; 1.8 s median, 2.9 s worst | 96% all, 93% held-out (14/15). Median 2.46 s over 3 runs (1.4 s on a single run), worst 15.4 s, cold load 3.5 s, RAM 274/283 MB. |
| Tuned SmolLM2 q4_K_M | Easy "not run", latency not reported | 96% all, 100% held-out. Median 2.05 s, worst 10.7 s, cold load 6.9 s, RAM 229/245 MB, prefill/decode 43/5.5 tok/s. |
| Model size | 87.5 MB | q4_0 91,726,944 B (= 87.5 MiB); q4_K_M 105,454,176 B. |
| Hard-set denominator | 38 = full task set including Hinglish? | 41 phrases in total; 38 = without the 3 Hinglish phrases (the 3 multi-step phrases are included). |

