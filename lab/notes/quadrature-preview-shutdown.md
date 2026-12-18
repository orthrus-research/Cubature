# Preview-pool threads after a world closes: no change needed in Quadrature

Measured 2026-11-16 on Cubature as it then stood, with Quadrature's distant
terrain sampling a Riven terrain preview on Cubature's client preview pool. The client did a
cold join and then left the world.

## Finding

When the world closes, Cubature withdraws the preview and stops the preview pool. Its sampling
threads end within a few seconds, but not immediately. The time a thread lingers is bounded by
the one terrain column it was sampling at the moment of withdrawal. Quadrature's job loop is not
the cause, and Quadrature needs no change.

## Evidence

- Stop line: `Client preview pool stopped: 4 threads told to stop, 3 waiting tasks withdrawn,
  4 running interrupted (preview withdrawn)`.
- Live preview-pool threads after the stop: 3 at 1.0 s, 1 at 2.0 s, 0 at 5.0 s. An earlier run
  showed 3 at 1.0 s. The preview's own build pool reached 0 at 1.0 s in every run.
- Thread dumps at 1, 3 and 5 s after the stop:
  - At 1 s, one preview thread was still running. Its stack goes from
    `DistantWorkers.run` → `WithdrawablePreview$Guarded.sampleColumn` →
    `TerrainPreview$1.sampleColumn` (Riven), and from there 79 frames deep into Riven's lazy
    regional builds: a drainage network, cold-terrain plans and coast forms, each under
    `SharedBuild` / `CellMemo` and `BuildPool.forEach`.
  - At 3 and 5 s there were none.
- The process exited normally, with 0 leak lines and no tile-failure line from Quadrature.

## What Quadrature already does right

- In `DistantWorkers.run`, `task.cancelled()` is tested before every row of a tile, and the tile
  ends early if it is set.
- `task.checkpoint()` is called between rows.
- `TerrainPreviewWithdrawnException` and `InterruptedException` are treated as a clean drop,
  not as a failure.

That is the contract `IClientPreviewWork` asks for.

## What Cubature guarantees

- Tasks still waiting when the preview is withdrawn become `WITHDRAWN` without running.
- Running tasks are interrupted.
- `Task.cancelled()` is true from the moment of withdrawal.
- The guarded sampler refuses every column after the revoke by throwing
  `TerrainPreviewWithdrawnException`, so a job stops at its next column at the latest.
- The pool's threads are low-priority daemons. They never hold the client open, and their
  results are never handed back once withdrawn.
- The log counts each pool's live threads 1, 2, 5 and 10 s after its stop, while any are alive.

## Where the delay lives

The delay is inside a single column, below anything the job loop or the guard can see. The
first column sampled in a new area can build a regional plan, which takes seconds. Riven's
regional builds ignore interrupts: they wait in `CompletableFuture.join()`, and `BuildPool`
loops do not check for one. So an interrupted thread finishes that column's builds before it
returns. Shortening it would be a Riven change: a cooperative stop between the items of a
regional build when the thread is interrupted, raised as a withdrawal for preview threads.
Quadrature can't shorten it from outside a column.

## Optional, low priority

No action is required. If Quadrature ever needs a faster stop for its own reasons (for
example, dropping tiles when the camera jumps rather than when the world closes), the place is
Riven's preview sampler, not Quadrature's row loop.
