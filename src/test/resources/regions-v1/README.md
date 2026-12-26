# A format 1.0 `cubature:regions` dimension

`TestRegionsCubeStorage.aV1WorldIsUpgradedInPlaceByOneManifestWriteAndKeepsItsValues` copies these files into a new
folder, opens them with the current storage, and checks that the open upgrades the group to format 1.1 in place: one
manifest write, the region files untouched, every value kept.

They were written by Cubature `dcb2e709` (OrthLib storage `b432f3f7`, format 1.0) through `RegionsCubeStorage`, with
the values of `TestPendingCubeWrites.tag`:

- cubes `(7i, -i, 16i)` for `i` = 0 to 3 hold `tag(i)`, one round each;
- column `(-40, 3)` holds `tag(9)`;
- the storage closed cleanly.

`files.txt` lists the files the test copies; `regions.lock` is left out. Do not regenerate them with a newer build:
they must stay what a 1.0 writer made.
