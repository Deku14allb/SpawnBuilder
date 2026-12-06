SpawnBuilder - paste .schem spawn builds on Paper 1.21.11

GET THE JAR (no programs needed on your PC):
1. Make a free account on github.com, click New repository, name it SpawnBuilder.
2. Upload everything in this folder (drag and drop on the "uploading an existing file" page).
   Make sure the hidden .github folder goes up too.
3. Open the Actions tab, wait ~1 minute for "Build plugin" to go green.
4. Click the run, download the "SpawnBuilder" artifact, unzip it -> SpawnBuilder.jar

INSTALL on mcserverhost:
1. Panel -> File Manager -> plugins -> upload SpawnBuilder.jar
2. Restart the server (this creates plugins/SpawnBuilder/schematics/)
3. Upload your .schem file(s) into plugins/SpawnBuilder/schematics/
4. In game (as op): /spawnbuild list, then /spawnbuild paste myspawn

COMMANDS
/spawnbuild list
/spawnbuild paste <file> [spawn] [noair] [y-3]
   spawn = paste around the world spawn instead of where you stand
   noair = don't replace existing blocks with the schematic's air
   y-3   = move it 3 blocks down (y2 = 2 blocks up)
/spawnbuild undo
/spawnbuild setspawn

NOTES
- Needs Paper or Spigot 1.21.x with Java 21.
- Reads Sponge .schem files (what WorldEdit saves). Old .schematic files won't load.
- Chest contents, signs text and other block entities are not copied.
