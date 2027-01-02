# Changelog

Player-facing changes to Gonka's MC Nations, newest first.

Each released heading is a git tag and a GitHub release. **This file is not published**
— release bodies on GitHub are deliberately empty — so this is the only record of what
each version changed, and it is what a rollback gets chosen from. `scripts/release.py
publish` still refuses a version whose section is empty or a placeholder, for that
reason. Write under **Unreleased** as you work; `scripts/release.py bump` dates it and
opens a fresh one.

Keep entries in players' terms. "Vassalage now requires a road between the two seats" is
an entry; "re-pointed `ColonyBridge` at the resolver queues" is not. The engineering
record lives in `docs/`, which deliberately stays out of this repo.

<!-- new entries go under Unreleased -->

## Unreleased

- **Colonies with no mayor say so.** The first time you walk into one, a message tells you it can be yours and how to take it. Once found, it is on the world map, marked "No mayor".
- **Goals for colonies and trade.** The advancements screen has a Trade page: a first Caravan Station, joining colonies by road, sea and rail, first sale and delivery, selling at a counter, taking over a colony, outposts and frontier camps.
- **More ready-built colonies in new land**, about one per continent
- **Crafts & Additions and Places are gone.** The download is about 130 MB smaller.
- **The server now keeps a record of blocks and storage players change**, so stolen items and wrecked builds can be put back. Type `/cl inspect` and click a block to see who touched it.
- **Fixed: new players got twelve advancements at once for mods that are not in the pack.**


## 0.28.0 - 2026-12-26

- **Fixed: neighbouring towns never sent gifts while the server's time of day was stopped.** Gifts now go by days played, whatever the sun is doing.
- `/roads` gives the real date a route opened.
- Operators: `/tick rate` goes up to 100 at most, and the server goes back to normal speed when the last player leaves. To pass time quickly use `/tick sprint`.
- Slurs and the like are refused in the names players give continents, regions, seas and rivers.
- Operators: `/atlas names` lists who named what and when, puts back every name a player gave (`revert`), and stops a player naming places (`bar`, `allow`).
- **Weather is rarer.** A region or sea has weather of its own about one day in four.
- **Fixed: the daily weather message repeated**, flipping between rain and fog just after dawn, and coming again when you left a region and returned or reconnected. Each place's weather is told once a day.
- A Mechanical Broker buys only what a colony has put up for sale, not its deliveries or goods marked never to export.
- The Hall of Fame credits a world first to the player who really did it first, as chat does.
- Operators: `/economy [days]` shows how much money was made and destroyed, what changed hands, and who holds it: colonies, sales on the way, bank accounts and players.


## 0.27.0 - 2026-12-16

- **Potions go in cocktails.** A potion from the brewing stand now adds its effect to a Signature Cocktail in the tavern's Shaker, the same as an aged drink: vanilla potions and the regional ones (Resistance, Absorption, Health Boost, Featherfall and the rest).
- **Road openings.** The first time a road, sea lane or railway joins two places, everyone online is told. `/roads` lists the routes opened lately.
- **Message in a bottle.** Fishing and trawl nets can bring up a rare sealed bottle. Open it for a map to a cache farther from spawn; the farther out you fished, the more common the bottles and the richer the cache, with regional specialties inside.
- **Specialties in the kitchen.** Regional specialties nothing used before now work as stand-ins in food and drink you already make: truffle mushroom rice and cheese, salt-cured kippers, resin wine, ghost-apple brandy and cider, orchid flower tea and more. The usual recipes still work.
- **Toasts.** Finish a tavern drink within 30 seconds and a few blocks of a friend and you all get Fellowship: slow healing and no hunger, for 5 minutes, longer the more of you there are.
- **Frontier camps.** An outpost 30,000 blocks or more from the middle of the world is a frontier camp: it joins a road from 192 blocks away, everyone's map shows it with its distance, and everyone online is told when one goes up.
- **Outposts are free.** Placing an outpost no longer costs spurs, however many you hold.
- **Envoys.** A colony that runs itself now and then sends a gift from its surplus to the nearest player colony it can reach. It travels like any shipment and arrives at your Caravan Station.
- **Farthest reach.** The server remembers how far from the middle of the world each player has gone. A new record is announced, and so is the first player across 30,000, 60,000 and 100,000 blocks; the ten farthest are flags on the web map, and `/atlas reach` shows the standings.
- **Mayor temperaments.** Every colony that runs itself has a temperament (builder, trader, fisher, farmer or scholar) that changes what it builds first and what it sells first. If you hand your own colony to the puppet mayor, you choose its temperament on the Mayor page or with `/mayor temperament`.
- **World map fixes.** Clicking a colony opens only its trade panel; the region card no longer opens on top of it and steps aside while the panel is open. Colony, nation, camp and shipment names on the map now show at normal size instead of tiny. Region cards are solid, stay clear of the map's coordinates and zoom readout, and on smaller screens move to the side so you can still see where you clicked. Xaero's buttons and menus work while the trade panel is open, its tabs no longer run into each other, and long colony names are cut short instead of running off the panel.
- **Region cards.** Every monster and animal on a region card is drawn again, at any screen size and GUI scale, and turns when you point at it. The card is shorter and tidier: labels sit beside their rows, enemy level and spawn rate share a line, and the misleading Plants row is gone.
- **Town Hall Mayor page.** Its bookmark is now fully on screen, above the others, and the page's text stays on its own side of the book.
- **Trade fixes.** A sale routed through an outpost that is taken down mid-delivery no longer gets stuck forever: the goods wait for another way on, or the buyer gets their money back. Goods sent back to a seller whose station is full wait there until there is room instead of vanishing. A colony can have up to 64 open orders.
- **Mechanical Broker.** A large till and a large card balance no longer print over each other.


## 0.26.0 - 2026-12-14

- **The founding grant is once per player.** Your first colony with a Caravan Station gets the 25,000 spurs; colonies you found after that do not. Colonies that already had the grant keep it.
- **Sell to any colony.** Stand inside a colony that has a Caravan Station, open the world map, click the colony and choose Sell. It lists what the colony will pay for the plain goods in your pack and pays in coins on the spot. Goods some colony is asking for pay well and show in green; goods nobody asked for pay very little. `/sell` sells what is in your hand. Worn, enchanted, named or filled items are not taken.
- **Colony owners set a daily buying budget.** At the foot of the Caravan Station's Trade Stats tab: how many spurs a day the colony spends buying from visitors (2,500 until you change it, 0 to stop) and its margin (empty for automatic). What it buys is held at the station for sale and goes to the Warehouse only when the colony asks for it.
- **Wanted boards.** Every colony's panel on the world map has a Wanted tab: the goods its counter is paying for because somebody is asking for them, what it pays against the usual price, and how many are wanted. You can read the board of any colony that is on your map.
- **Selling a colony what it needs pays extra.** Sell a colony goods it is asking for itself, when you are not one of its own people, and you are paid about a fifth more than the colony spends.
- **Fire cannot burn a colony.** Inside a colony's borders a fire goes out within a couple of seconds and burns nothing, wherever it was lit and whatever lit it. A fire on netherrack stays lit and does not spread.
- **Claims hold against more than hands.** From outside a colony or outpost you can no longer pour a bucket into it, let water or lava flow in, fire a dispenser into it, print into it with a schematicannon, glue its blocks onto a contraption, or drill, saw, roll or harvest into it with a machine built outside it. A tree felled outside stops at the border. Big Cannons shells and Alex's Caves' nuke break no claimed blocks.
- **Boss arenas are far from spawn.** In newly explored land, Cataclysm's boss arenas no longer appear within 30,000 blocks of the middle of the world (3,750 in the Nether). Arenas already found stay where they are, and Cataclysm's small ruins still turn up anywhere.
- **New colonies stand apart.** A Town Hall can no longer be founded where its borders would come within 512 blocks of another colony's, or of an outpost. You are told which one is too near.
- **Outposts.** A new block you craft and place to claim a spot without founding a colony. It claims 5 by 5 chunks: nobody but you and the players you trust with `/outpost trust` can build, break, open chests or blow things up there. Your first outpost is free; each one after costs 2,500 spurs more than the last. It has to stand 512 blocks from any colony's borders and from any other outpost.
- **An outpost trades like a colony.** It has its own shelf and bank and is a place on the world map. Put a Mechanical Broker in it: in sell mode it puts your goods up for sale, in buy mode it collects what you ordered. Stand in your outpost to order goods from the map, and pay with what you put in using `/outpost deposit`. The block cannot be broken while it still holds goods or money.
- **Roads reach outposts.** Run a colony's road signs to within 96 blocks of an outpost and it is on that road. The colony sends its own caravan out to fetch or deliver. Outposts are not linked to each other, and not by water.
- **Sell at an outpost.** An outpost's owner can open a counter with `/outpost budget <spurs a day>` and set its margin with `/outpost margin`. Visitors then sell to it from the world map as at a colony. It is shut until the owner sets a budget.
- **The Caravan Station is an early building.** Its hut is crafted with a hay bale where the brass casing was, and level 1 is planks, gravel and fences with no train station. A new level 2 adds the train station, a postbox and a line of track. A level 1 station built before this update loses its train station if it is repaired; upgrade it to level 2 to get it back.
- **Fewer ready-built colonies.** In newly explored land, the empty ready-built colonies that Minecolonies scatters about are far rarer: about one to a continent. Any already found stay where they are.
- **Ready-built colonies come alive.** Walk near one and it becomes a colony with no owner, its buildings at the level they were built.
- **Take over a colony with no owner.** Stand inside it and run `/mayor volunteer`: it is yours. It costs nothing, and you can hold more than one. Nobody can take over a colony that has an owner.
- **Colonies with no owner run themselves.** While a player is in it, an unowned colony builds and upgrades one project at a time, places new huts on open ground inside its borders, a fisherman's hut by open water, teaches its crafters and researches what it needs, until it is a town of about twenty at Town Hall level 2. Owners can switch the same on for their own colony.
- **The Mayor page.** A new bookmark in the Town Hall window: whether the colony runs itself, its daily budget for buying through the trade network (2,500 spurs unless the owner changes it), what it spent today and what it will do next. Only the owner can change it. Your own orders at the Caravan Station are never held to the budget.
- **New potions at the brewing stand.** Regional specialties brew Featherfall (no fall damage), Wayfarer (your mount runs faster) and Cleansing, and potions of Resistance, Absorption, Health Boost, Dolphin's Grace, Conduit Power and a long Luck. Some specialties also make longer or stronger vanilla potions; redstone and glowstone still work.
- **Oceans have a card.** With the world map zoomed out to ocean names, click the sea inside an ocean to open the ocean's own card: its name and who discovered it. Its discoverer can rename it there.
- **Rivers can be renamed.** Click a river's name on the world map to open its card. The player who discovered the continent can give the river a new name.
- **Names on the web map.** Every discovered continent, region, ocean and sea is labelled on the web map with its name and who discovered it.


## 0.25.0 - 2026-12-10

- **Discovery advancements.** A new Atlas tab on the advancements screen, 22 in all: setting foot in named regions by rarity, reaching other continents and the frontier, sailing rarer seas, going down into a trench, finding regional specialties, and being the first to set foot somewhere. Most pay out once in experience and a few items. Anyone who already found a region, continent or sea first gets that advancement on their next login; places visited before this update count when you next walk or sail into them.
- **Far seas are stranger.** Seas 30,000 blocks or more from where the world began roll uncommon, rare and legendary sea types more often, and more so at 60,000 and 100,000. Seas anyone has already sailed keep the type they have.
- **Two new region traits on undiscovered land.** Oil Country has far more oil deposits underground. Sun-scorched, on hot frontier land, sets you alight in daytime sun without a helmet and gives Create boilers two free levels of heat. Continents anyone has already reached do not change.


## 0.24.0 - 2026-12-09

- **Builders no longer get stuck on the Florist or the Chicken Herder.** In the Minecolonies
  Original style, a builder handed a level 1 Florist or Chicken Herder stopped with an error
  and was paused, then the next builder took the order and stopped too, until nothing in the
  colony got built. Those two blueprints are read correctly now, and a build order already
  stuck this way carries on by itself. (omnifix 1.16.1)
- **Regional specialties.** Every themed region (the Great Desert, the Glass Coast, the Lost
  World and the rest) and every rarer kind of sea now has one good of its own, found nowhere
  else: Desert Glass, Coast Crystal, Storm Pearls from a Maelstrom, 44 in all. You come by a
  region's specialty by working there: mining its stone, felling or harvesting what grows,
  hunting what lives there, or for a sea, trawling and fishing it. Each is a small chance, and
  the region's and sea's map cards name the specialty. Ordinary regions, common seas and the
  starter continent have none. (atlas 1.35.0)
- **Luxury goods make colonists happier.** Specialties are luxuries. Put them in your Caravan
  Station: every different kind in stock raises a Luxury Goods bonus on all your citizens'
  happiness, up to eight kinds. A big pile of one kind counts once, so variety is what matters.
  Citizens use them up slowly, one of each kind a day for every 25 citizens. Colonies trade
  them on their own: a colony keeps eight of each kind, sells any more it has, and buys the
  kinds it is short of from colonies on its network. (thee 1.63.0)
- **Trade is safe on the road.** Caravans are no longer lost on the way, and a caravan's porter
  can no longer be hurt or killed for its cargo. Colony boats were already safe. (thee 1.62.0)
- `/nation info` no longer lists leases and member benefits while those are switched off.
- **Order goods from the world map.** Stand inside a colony you help run, open the map and
  click any colony to see what it sells. Click one of its goods, type how many, and Order: the
  order goes to the colony you are standing in, the same as one placed at its caravan station.
  It is filled from the nearest colonies on your trade network that have the goods, several of
  them if one does not have enough, and the box tells you how much is on offer before you
  confirm. Your own colony's panel has an Orders tab listing what is still to come, with an x
  to cancel. (thee 1.61.0)


## 0.23.0 - 2026-12-09

- **Sea routes on the world map follow the water.** A water route is drawn along the path
  boats really sail, round coasts and through straits, in place of a straight line between
  the two colonies, and a boat's marker moves along that path. (thee 1.60.0)
- **Ocean currents change how long a colony boat takes.** Water it sails with the current is
  covered faster, water against it slower, so a crossing can take a different time each way.
  Boats still take the shortest water path and do not go looking for a current, so on most
  routes the difference is small. (thee 1.60.0)
- **A colony's trade boat is a chest boat.** It carries what a chest boat holds, 27 stacks,
  and takes everything waiting for the same colony in one trip until the chest is full.
  Anything left over waits for the next boat, which needs its own food. A player's ship
  still loads only what its own chests and barrels have room for. (thee 1.59.0)
- **Sea routes between far colonies are found.** Two colonies with docks an ocean apart
  could wait half an hour or more for their sea route to appear, depending on which coast
  the search happened to start from. It now searches from both coasts at once, and the
  route between subwayn's coast and The Empire shows up in about ten minutes. (thee 1.58.1)
- **Fog you can see.** Fog days, sea fog, ash fall and sandstorms were drawn in a way the
  pack's shader and Distant Horizons both ignore, so for most players they did nothing. They
  are real now: things fade with distance until, three chunks out on a fog day, there is only
  grey, sky included. Ash is thicker (two chunks) and sandstorms are tan. It rolls in over
  half a minute, stays out of caves and closed rooms, and costs no frame rate. (atlas 1.34.0)
- **Ocean currents.** Bands of moving water about 300 blocks wide now circle the open oceans
  and run along coasts some 700 blocks out. They bend around land, islands and ice fields and
  never run through them, and they leave narrow straits alone. A current carries a ship or a
  boat along at 3 blocks a second: drift with it, or sail with it for the extra speed. On the
  water it shows as lines of foam drifting the way it runs, and the world map marks every
  current with arrowheads. Nothing in the world itself changes, so they are in every sea,
  explored or not. (atlas 1.33.0)
- **Ocean names and sea names no longer share the map.** Zoomed out, the map shows only ocean
  names, in blue capitals. Zoomed in, it shows only the sea regions, in white like every other
  region. A sea card's title is white too. (atlas 1.32.2)
- **Frontier tier no longer shown.** The continent card and the region card no longer name a
  frontier tier. The tiers still work as before.
- **Shorter wait at a new continent.** The first time anyone reaches a continent with great
  rivers, the world works out where they run before it can make any land there. That pause was
  about fourteen seconds and is now two or three. The rivers themselves come out exactly the
  same. (atlas 1.32.1)


## 0.22.0 - 2026-12-07

- **Great rivers.** Continents nobody has reached yet get a river system of their own. The old
  small rivers are gone from their gentler land, but hills and mountains keep theirs: the rivers
  carved through rock as canyons and half-roofed tunnels. The smallest landmasses get no great
  river. One to three great rivers rise inland,
  most in a lake, and wind down to the sea with tributaries joining on the way. Most of them split
  into a delta as they near the coast, fanning out to anything from two to nine mouths; some carry
  a braided side channel around a long river island, or swell into a river lake part-way down.
  Larger continents sometimes hold an inland sea at their heart, with every great river flowing
  out of it to a different coast. Channels are six to sixteen blocks deep and the main ones 30 to
  70 blocks wide. Land already explored, and the starter continent, keep their rivers as they are.
- **Waterfalls.** Great rivers never slope. A river runs in level stretches a few hundred blocks
  long, each as high as the land it crosses allows, and steps down from one to the next in a
  waterfall: a single block on a gentle slope, dozens where it leaves the highlands. The last
  stretch of every river is at sea level, so a ship can sail in from the ocean as far as the first
  fall; above it the river, its lakes and even an inland sea can stand high in the hills.
  Tributaries can arrive above the river they join and pour into it. Through low country the banks
  are gentle; where the land stands well above the water the river runs in a gorge. Rivers tend
  to rise on the highest ground around, though some still start in the lowlands. Falls come in
  three kinds: the whole river going over at full depth, a thin sheet spilling across a rock sill,
  and a broken lip where teeth of rock stand out of the water and the river pours between them.
  Once a continent's rivers exist they are saved with the world, so later updates to the terrain
  cannot move a river that has already been found.
  Every fall drops into a plunge pool, a rock-walled bowl deeper than the river, and the sides of
  a river valley climb in grassy terraces instead of a bare slope.
  Rivers, their tributaries and inland seas have names ("River Varrow", "Osk Beck", "Lake Thial"),
  written on the world map once someone has been near them.
- **Irregular seas and island chains** (for new and regenerated oceans). Sea regions come in
  different sizes and shapes, and two seas in five hold a chain of four to nine islands. Every
  island is a region of its own, rolled like a mainland region: its own stone, ores, plants, trees,
  animals, monsters and climate, a first finder, and a card on the map. Islands are named as
  islands ("Thelon Isle", "Osk Cay", "Meth Skerry") and so are their chains ("Saeraex Islands",
  "Isles of Woul").
- **Frontier tiers.** Continents nobody has reached yet now belong to a tier by how far they lie
  from spawn: the Frontier from 30,000 blocks, the Wilds from 60,000 and the World's Edge from
  100,000, shown on the region and continent cards. The farther the tier, the more often a region
  is a preset (and a rare or legendary one), the more traits regions carry, the more often ores
  come up abundant, and the more often an intruder lives there. Some finds only exist out there:
  Blessed and Cursed regions from the Frontier, Shattered and Tempest-wracked from the Wilds,
  Overrun and Weightless at the World's Edge; The Wrong Dimension, The Tainted Lands and The
  Toxic Barrens no longer turn up nearer than the Frontier. Land already explored is unchanged.
- **Ore bonus by distance grows more slowly.** Ores now gain 4% more drops per 1,600 blocks from spawn
  instead of 10%, up to four times (was six): about double at 45,000 blocks, where it was nearly
  fourfold. Ore experience follows the same slower curve, up to six times.
- Ash Fall is back as its fog alone, thicker than before, with no coughing.
- **Trenches in any deep sea.** Trench seas keep their canyons, and every other unexplored deep sea
  now has stretches of trench too, instead of none at all.
- **Abyss seas.** The Abyssal Chasm is now a kind of sea region: an Abyss sea has the chasm under
  its whole floor, edge to edge, and other unexplored seas have none. Seas already explored keep
  the chasms they have.
- **Daily weather.** Every dawn each region and sea rolls for a day of its own weather: thunderstorms,
  rain or fog. You are told once when you meet it. Regions with storms of their own keep them, and
  Calm Waters and Hallowed Ground stay fair.
- **Region hazards, a quality pass.** Venom, Whispers, Miasma and Pollen are gone.
  Tremors now crack stone to cobblestone, cobblestone to gravel and gravel to dirt or sand, and shake
  loose gravel, sand and dirt off ledges (never inside a colony). Gusts can push you off an edge.
  Gloom is kept off by a light held in your hand. Unending Dusk is phantoms at any hour, without the
  darkness.
- A diving suit (a diving helmet plus a backtank, diving boots, chestplate or leggings) protects you
  from Frigid Water and Witchwater.
- **Far less frozen ocean** in unexplored seas: only some of the coldest sea regions freeze, the rest
  are cold open water. Seas already sailed keep the ice they have.
- **Chitin Block.** Nine Deep Chitin craft into a Chitin Block, and back.
- Reinforced Hull Plate is now a Chitin Block ringed with eight iron sheets, making eight plates. It
  weighs the same as other metal blocks on a ship now, and is as tough as before.
- Reinforced Glass takes four Deep Chitin and five glass for five; an Abyssal Lamp takes one Deep
  Chitin and a glow ink sac for one.
- Deep Chitin mounds also form on the floor of unexplored Abyssal Chasms, more thickly than at sea.
- **Colony trade panel on the world map.** Click anywhere inside a trading colony's borders to open
  its panel at the side of the map: its caravan station and dock, and a scrolling list of everything
  it has for sale. It replaces the small card that only showed while pointing at the colony's square.
- **Oceans are made of sea regions.** Every stretch of an ocean with its own sea type, water and
  hazards is now a named sea region, and its card says which ocean it lies in. Zoom the world map
  out for ocean names, in for sea regions, the same as continents and their regions.
- The first player to sail into a sea region can rename it from its card; the ocean has its own
  first finder. Oceans and seas already named keep their names.


## 0.21.1 - 2026-12-07

- Fixed a possible server crash on restart when a ship was being kept loaded.


## 0.21.0 - 2026-12-07

- **Trading colonies on the world map.** Every colony with a caravan station or a dock now has a
  square on the map: gold for a station, blue for a dock. Point at one to see its name, whether it
  has a station and a dock, and what it has for sale.
- Trade routes on the world map are drawn wider with a dark edge, so they are easier to spot.
- Fixed the server freezing for a second or two when a ship, or a player riding one, moves into
  terrain that is still generating
- Reinforced hull plate and reinforced glass now join up seamlessly, without a frame between blocks
- Deep Chitin encased shafts, cogwheels, fluid pipes, gearboxes, chain drives, gearshifts and clutches:
  encase a shaft, cog or pipe with a Reinforced Hull Plate, or craft the others with one. They hold to
  the same 300 m as the hull plate
- **Sea trade between continents.** Colony boats now link any two colonies with a dock (a built
  fisherman's hut) joined by explored water, up to 25,000 blocks apart instead of 1,500. A route
  appears once someone has sailed the water between the two docks; unexplored sea still counts as land.
- A dock now uses any water within reach of it, so a fishing pool beside the hut no longer hides the sea.
- A colony boat on a crossing longer than five days is no longer written off before it arrives.
- Caravan stations no longer ask other colonies for the dishes on a restaurant's menu.
- The Sculk is shelved until it gets its own update: it no longer grows, spreads, invades, pays
  bounties, blocks colony claims or shows on the web map. Nothing is deleted.
- **Trawl nets reworked.** A net now catches by how many of its faces touch water. A face counts
  when it opens onto the outside of the ship and looks into water, so nets go in the hull's side or
  bottom below the waterline, or hang outside it; a net on deck or in a sealed hold catches nothing.
  One wet face is very slow (about one catch per 1,000 blocks sailed). Each further face adds the
  same again, up to five times that with five faces. Nets packed side by side cover each other.
- Every net on a ship now makes its own catches, so a ship with many well-placed nets brings in many
  times more. Each net lands at most one catch every 8 seconds, and water a net has just trawled
  gives that net nothing for 30 minutes.
- Most of what a trawl net brings up is now basic: fish (cod, salmon and Tide's sea fish, with bigger
  fish in deeper water), driftwood logs of several kinds, nuggets, sea junk, and sand, gravel, clay
  and cobblestone. Ores, ingots, bottles of enchanting and gems are much rarer, and copper ingots are
  no longer a common catch.


## 0.20.0 - 2026-12-04

- Create Deep Seas updated to 3.4.8: floaters no longer make boats bounce, 2x2 and 3x3 submarine propeller clusters, pump controller, onboard computer, sonar, and High Seas sails, boat engine, anchor and buoy
- Added Create: Radars, Create: Aeroworks, Vista, VS / Sable Hose Connectors and Create Cardan Shafts


## 0.19.1 - 2026-12-04

- Fixed two server memory leaks that kept players loaded on the server after they logged out:
  one through the /bluemap command, one through Effortless Building's undo history. Effortless
  undo history no longer survives logging out.
- Fewer monsters at once in the overworld: the natural monster cap is halved everywhere, so
  caves no longer fill back up with a crowd while you mine. Mob farms produce less too.


## 0.19.0 - 2026-12-04

- Open water is now grouped by the land around it. The empty ocean between continents is
  one or two great oceans instead of half a dozen same-sized seas; water along a coast is a
  sea that follows that coast, and narrow water between continents is a strait. Each part of
  an ocean still has its own weather, hazards and depth, shown on its map card. Sea names on
  the map are smaller.
- Far less of the sea freezes over: about a third as much frozen ocean and fewer icebergs.
- Each new sea has its own seabed - sand, gravel, clay, mud, red sand, calcite or tuff -
  shown on its map card. Seas players have already reached keep their ice and floor.
- Trench loot is rebalanced. Most wrecks and ruins now hold good mid-tier loot without
  tridents, diamond gear or mending. The best of the trench waits in two places worth
  hunting: the treasure chest of a wreck whose mast still stands, and a chest lit by four
  sea lanterns - which is also what every trench map now leads to.
- Rough Seas is gone from every sea.
- Reinforced Glass is now see-through, with a chitin-framed edge. Reinforced Glass and the
  Abyssal Lamp are as tough as Reinforced Hull Plate, and all three are light on vehicles.
- New uses for Deep Chitin:
  - Chitin Trident: upgrade a trident on the smithing table with a Chitin Upgrade template
    (found in trench hoards) and a Deep Chitin. It keeps its enchantments and name, hits
    harder thrown and in hand, and lasts four times as long.
  - Chitin Arrows: pass through several mobs and ignore armor.
  - Chitin Bait: Tide bait with a large luck bonus, for rarer catches. One per catch.
  - Air Tank Upgrade for Traveler's Backpack: about 45 seconds of air under water while the
    backpack is worn, refilling out of the water, with a meter beside the backpack screen
    and over your air bubbles.


## 0.18.0 - 2026-12-04

- Caves no longer fill up with a single kind of monster. Underground, a region's monsters now
  join the usual cave mix instead of replacing it, so a zombie-heavy region still has more
  zombies below ground, alongside skeletons, creepers and spiders.
- Colonies now pay for fish and sea catch. Every Tide fish, Crabber's Delight catch,
  pufferfish and tropical fish used to sell for 1 spur; they are now priced like cod and
  salmon, with rarer, deeper, Nether and End fish worth more and legendary fish 300. Heart of
  the Sea, Deep Chitin, turtle scutes, sponges and sea pickles have proper prices too.
- Storage blocks, crates and barrels now sell for what their contents are worth, so buying
  one from a colony and crafting it back into ingots or crops no longer turns a profit.
- Added spark, a performance profiler, so server lag and memory use can be investigated.


## 0.17.1 - 2026-12-03

- The pack's own ocean monument, the Trident Trial monument, now also rests on the floor of
  the deep seas instead of floating high above it.


## 0.17.0 - 2026-12-03

- Ocean monuments in the deep seas now rest on the sea floor instead of floating high above
  it. Monuments that had already started generating keep their place.
- **Trench maps.** A trawl net in deep water can bring up a Trench Map, marking a trench a few
  hundred blocks away. A buried cache of trench treasure is always waiting at the X.
- Treasure maps from trawl nets no longer cause a moment of server lag. They now start
  blank and fill in as you sail into the area they cover.


## 0.16.0 - 2026-12-03

- Seas now begin a couple of hundred blocks off every coast, instead of up to 1,500 blocks
  out around the biggest continents. Water just off a big continent may now take its sea's
  monsters, weather and effects instead of the nearby land region's.
- **Trenches are ravines.** The deepest water drops away between steep walls instead of a long
  slope, and the ravine floors are littered with sunken shipwrecks, ocean ruins and buried
  caches full of treasure. Trenches already explored keep their shape.
- Deep Chitin now forms mounds that stand well above the sea floor, easy to spot by lamplight.


## 0.15.0 - 2026-12-03

- **Named seas.** Open water past the coasts is divided into seas, each with a name, a card on
  the world map and its own character: rough seas, sea fog, stinging jellyfish, frigid water,
  witchwater, calm waters, clear water, dolphins, treasure tides, glowing water at night and
  more. The first player to sail a sea finds it and may rename it. The waters around the
  starter continent are Home Waters and stay calm.
- **Deep ocean.** Seas nobody has sailed yet are now deeper the farther they are from land,
  and some hide trenches over 100 blocks deep. Seas already explored keep their floor.
- **Pressure.** At trench depth the water crushes a swimmer without a diving helmet. Any
  diving helmet protects, and so does the inside of a submarine.
- **Submarine hulls by material.** Wood holds to about 24 blocks deep, stone 45, iron and
  copper 100. Deeper still needs obsidian, netherite or the new deep-sea blocks.
- **Deep Chitin.** A new ore on deep sea floors. Eight iron ingots around one Deep Chitin make
  four Reinforced Hull Plates (very tough, rated for any depth). It also makes Reinforced
  Glass for pressure-proof windows and Abyssal Lamps (with one glow ink sac).
- **Trawl Net.** Place one on a ship (a fishing rod in 8 string) and it fills as you sail
  new water: fish and sea goods near the surface, rarer treasure in the deeps and trenches,
  and things dredged off the seabed when it runs low. Water you just trawled gives nothing.
- Deep water has its own monsters, kept out of lit water and colonies, so a lamp-lit
  seafloor base stays safe. The deep gets darker the farther down you go.
- **Weather by place.** Regions and seas now have their own storms: thunderhead regions
  storm often, rough seas get squalls, corrosive rain actually falls, sandstorms blow up,
  and calm waters and hallowed ground never rain. Skies, clouds, fog and water take the
  colour of where you are.
- Rough seas slow and rock Aeronautics and Deep Seas ships as well as boats, harder in
  storms. Calm waters speed them up.
- Fishing from a moving ship or boat works: the bobber travels with you.
- Ships that carry colony trade now tell everyone aboard what was unloaded, what went
  aboard and where it is going, and warn when cargo was taken out of the hold.
- Sailing an Aeronautics ship, airship or submarine counts for discovering seas.


## 0.14.3 - 2026-11-28

- Mob Champions are much rarer: about 1 in 31 monsters instead of 1 in 13, and a tenth of
  that near a player who has stood in one spot for 3 minutes, so AFK farms stop being a
  champion source.
- Champions no longer spawn with Fire Resistance; campfires, lava and Fire Aspect hurt them.
  Champions already in the world keep it.
- Far From Home's ore bonus now covers modded ores too, and Silk Touch no longer gets it.
- A region's card on the world map shows its enemy spawn rate: Low, Normal or High.
- **New: Track Planner, Factorio-style rail planning for Create trains.** Craft a Rail Planner
  (andesite alloy, a map and a compass), right-click where a line starts and right-click the
  destination: it finds a route up to 4,000 blocks long that Create's track rules allow, avoiding
  water, steep climbs and deep valleys. You can also plan by clicking two points on the world map
  (the rail button, top left).
- Planned lines show as ghost track in the world, through walls, and on the world map, with
  their length and how much track they need. Ghost track disappears as pieces are built.
- **Build a line by hand:** press B (or sneak-right-click the air) to switch building on, then
  walk along your line holding the planner. Pieces within 8 blocks get built from your
  inventory: track, plus a pickaxe, shovel or axe for anything in the way (tools wear, you keep
  the drops). Land claims are respected.
- **Or let a train build it:** put a Track Layer on a train car with chests of track. As the
  train drives along your line it lays the next piece within 12 blocks; put drills on the front
  to clear the way. If it runs out of track it says so and brakes, so mind your speed.
- Only a line's owner (or an op) can build or remove it.
- Lines can join existing track: click a track as the start or destination and the line
  connects exactly onto it, carrying on from the end of a track or branching off the middle of
  one with a junction.
- **Double track:** press N with the Rail Planner to plan every line with a second one beside it
  (on the right or the left, 4 blocks apart), following the first line's curves and heights.
  On the world map, the button under the rail button switches it too.
- Building never digs up chests, stations or machines in the way; it tells you to move them.
- The Track Layer has its own look, and only works while it has a redstone signal (its arrow
  lights up). On Create trains, power it before assembling the train, then switch it on and off
  as you drive with Contraption Controls; on Loconautics trains a lever on the car does it.
- **Automatic signals (prototype):** switch them on with the signal button when planning on the
  world map, and the line gets a Create signal every ~80 blocks, 3 blocks beside the track, topped
  with 3 metal girders and a Steam 'n' Rails semaphore whose arm reaches over the track. Double
  track gets them in pairs on both outsides, set up for right-hand running (each signal on the
  driver's right). They show as ghost posts and go up as you build: by hand or by a Track Layer,
  from a signal, 3 girders and a semaphore each. `/trackplan signals <id> off` drops the ones still
  to go up. Lines planned with the Rail Planner itself never get signals.
- **Signals on existing track:** on the world map, switch the planning clicks to existing track (the
  fourth button) and click two points on track that's already built: it gets the same signals, every
  ~80 blocks on the right of trains running from the first point to the second. On double track,
  signal each line its own way; the second line's signals line up with the first's. Track that
  already has its signals is left alone. Also `/trackplan signals along <from> <to>`.
- The world map's planning options (double track, signals) fold into the rail button while you
  aren't planning; small marks on it show which are on.
- Fixed: double track could fail to plan beside a line with tight back-to-back curves.


## 0.14.2 - 2026-11-28

- Monsters and animals a region lists on its map card now actually spawn there. Since
  regions got their own mob lists, the vanilla monsters they rolled (creepers, zombies,
  skeletons, spiders and the rest) never spawned naturally, and rolled animals never came
  back after a chunk was first made. Abundant ones are now properly common, so expect
  busier nights everywhere.


## 0.14.1 - 2026-11-27

- Monsters are fairer. A level 6 monster now has exactly stock Minecraft health and damage;
  lower levels, near spawn, are weaker than vanilla. Difficulty climbs more gently with
  distance: the first ring of continents around the starter one is now levels 8-11.
- No champion monsters (Thaumaturge or Mob Champions) on the starter continent. Champions
  already there lose their bonuses the next time they load.
- Elsewhere a monster can only be one kind of champion, and Thaumaturge champions get
  stronger with distance instead of a flat +100 health everywhere.
- Long-lived monsters that were over-scaled by older versions are brought back in line.


## 0.14.0 - 2026-11-27

- Continents nobody has reached yet are wilder: regions now have hazards (freezing, poisoned
  water, scorching sun, thorns, radiation and more) and boons (free boiler heat, faster
  windmills, fertile soil, longer-lasting potions, low gravity and more). The map card for a
  region lists them, with what protects you.
- Region presets reworked, including the Overgrowth; seven new ones, among them the Lost World.
  Ordinary regions can roll traits, and very rarely a dangerous intruder from far away.
- Map cards show the enemy level range. The continent card shows deaths, the deadliest foe and
  champions slain, and no longer runs off the screen.
- Mob Champions are rarer, legendary ones most of all; some regions breed more of them.
- Everything already explored, the starter continent included, is unchanged.


## 0.13.2 - 2026-11-27

- Fixed: walking into a Station Hand kicked you from the server with "Internal server error".
  Station Hands now talk like Couriers.


## 0.13.1 - 2026-11-27

- **Fishing is now Tide.** Aquaculture 2 is gone, replaced by Tide (100+ new fish, a catch
  minigame, new rods, bait and an Angling Table). Tide fish go on the Farmer's Delight cutting
  board for fish slices, which work in fish stew and the other seafood recipes.
  **Aquaculture items and blocks are removed from the world: Neptunium gear, tackle boxes and
  everything in them, and fish mounts. Empty your tackle boxes before updating.**
- **New: Crabber's Delight.** Crab traps you bait and leave underwater, crabs, and new seafood
  dishes for Farmer's Delight.
- The old Fishing Overhaul minigame is removed; Tide has its own.


## 0.13.0 - 2026-11-27

- **New worker: the Station Hand.** Hire up to two at each Caravan Station. They do all the
  carrying there: export goods from the Warehouse to the station, imports from the station to
  the Warehouse, food for caravans getting ready to leave, and cargo between the station and
  its train platform. Couriers no longer go to the Caravan Station at all, so **a station needs
  a Station Hand to move goods to and from your Warehouse.**
- **Trains are unloaded and loaded by hand.** With Station Hands working, a train's cargo is set
  down on the platform and carried into the station a stack at a time, and outgoing goods are
  carried out to wait for the next train. When nobody is around, trains still trade on their own.
- **The Foremen's Hut can no longer be crafted.** Colony-to-colony trade now goes only through
  Caravan Stations. Foremen's Huts already built keep working; the Freight Depot is unchanged.
- Automatic exports now read your Warehouse correctly; they were counting some items two or
  three times.

## 0.12.1 - 2026-11-26

- **Orders from the Imports tab now fill.** An order ships right away, whatever the amount,
  from the nearest colony that has the goods at its Caravan Station. If none does, the nearest
  colony whose Warehouse holds them fetches them to its Station and sends them on. Each order
  now says why it is waiting: on its way, being fetched, not enough colony money, over your
  max price, or nobody you can reach has any.
- The station window updates as soon as you place or cancel an order.
- **Windmills turn faster the higher you build them.** No bonus at sea level, rising to double
  speed (and double stress capacity) at the top of the world. Existing windmills pick it up the
  next time they are stopped and started.


## 0.12.0 - 2026-11-26

- **New tabs in the Caravan Station.**
  - **Shipments:** everything coming in or going out, what it's doing right now (packing,
    on the road, waiting for a train or boat, held at a colony on the way) and when it arrives.
  - **Network:** every colony you can trade with, how far, which colonies the goods pass
    through, whether by road, rail or water, and what each one sells.
  - **Exports** (was Minimum Stock): your own amounts plus what the station sells on its own,
    with an On/Off switch per item for the automatic ones.
  - **Imports:** order goods from anywhere on your network. You see the nearest seller and the
    estimated cost before you place the order, and you can set a maximum price per item. Below
    it, what your colony is asking for on its own and how much of it is on the way.
- **Trade routes on the world map.** Roads, railways and water routes between colonies are
  drawn on Xaero's world map, and your colony's caravans and boats show where they are, what
  they carry and when they arrive. Other colonies' shipments stay private.


## 0.11.0 - 2026-11-26

- **Colonies trade across the whole network.** A colony can now buy from any colony its
  roads, docks or railways lead to, not just its neighbours. Goods travel the best route
  through the colonies in between, and each colony on the way feeds the next leg and earns a
  small fee for carrying it on.
- **Money is back.** Every colony with a caravan station gets a one-time grant of 25,000
  spurs. Colonies pay for what they import, and a colony earns a bonus when its goods fill
  another colony's request. A small market fee comes off each sale. Nations are still
  cosmetic.
- **Bigger shipments, no more one-carrot caravans.** Caravans carry at least 64 items. A
  smaller order still goes out, but only after waiting a day. How much a caravan can carry
  now runs from 256 (town hall 1) to 1,024 (town hall 5).
- **Stations export surplus on their own.** Stone, wood, ore and crops your Warehouse holds
  beyond 256 are offered for sale automatically, unless your colony needs them. An export
  quota you set still overrides this.
- **Caravans are rarely lost on the road now**: at most a 2% chance on the longest routes.
- **Cobblestone generators make normal cobblestone and stone again.** Inert cobblestone is
  retired for now. Any inert cobblestone or stone you already have can be crafted back into
  the normal block, one for one.


## 0.10.0 - 2026-11-25

- **Colonies can trade with your Create storage.** Build a Freight Depot (Create: Colony
  Logistics) and link it to a Stock Ticker. Its Logistics Coordinator and Packer Agents fill
  colony requests from your Create network by train, and ship surplus back.
- A colony now stays loaded for 5 minutes after its last member leaves, down from 20.


## 0.9.2 - 2026-11-25

- **Generator cobblestone and stone can be crafted with.** Cobble and stone from a lava+water
  generator now make stairs, slabs, walls, stone tools, furnaces, levers, pistons and other
  building and redstone pieces. They still can't be smelted, milled, crushed, or turned into
  andesite, diorite or mossy cobblestone, so a generator still can't farm ores.
- Silent Gear can no longer salvage stone tools back into cobblestone.


## 0.9.1 - 2026-11-24

- **The server no longer crashes when you walk up to certain contraptions.** A contraption
  whose collision went haywire took the whole server down a second after anyone loaded in
  next to it, and again on every restart. Now it just doesn't push you for that moment.


## 0.9.0 - 2026-11-24

- **Builders take generator cobble.** Colony Builders now accept the inert cobblestone and
  inert stone from cobblestone generators wherever a building needs cobblestone or stone,
  whether it's in their hut or in the warehouse. It is still useless in every recipe.
- **Saddles can be crafted:** three leather, two string and three iron ingots.
- **Auto-updating launcher.** The pack checks for a new version before the game starts.
- **Trampled grass matches the grass around it.** It was a duller, greyer green than
  untouched grass; it now gets the same colour.


## 0.8.0 - 2026-11-24

- **Name the land you discover.** The first player to set foot on a continent or region
  is its discoverer: open the world map, click the region, and click its name to rename it.
  Everyone sees the new name straight away. Land already explored goes to whoever steps on
  it first from now on.
- **Continent cards.** Zoom the map out to continents and click one to see who discovered
  it, its regions at a glance, and how many colonies, train stations and Nether portals it
  has. Nether portals are counted from this update on.
- **Translating a cave tablet no longer kicks you.** Finishing the Spelunkery Table
  minigame, or reading a Cave Codex, disconnected the player (and anyone nearby) from the
  server. Cave Book research now unlocks normally.
- **Monsters now match the gear you have where you meet them.** The starter continent is
  unchanged. Across the sea, monsters level up more gently and wear iron at most; diamond
  gear stays rare until about 40-60k blocks out, netherite until further. Past five or six
  continents out, it gets brutal on purpose. Skeletons keep their bows, creepers and
  spiders no longer wear invisible armor, and monsters no longer grow stronger every time
  their area reloads.
- **Paths wear in where people walk.** Grass slowly tramples to dirt, then coarse dirt, and
  eventually a dirt path wherever players, villagers, colonists and caravans travel often.
  It takes dozens of crossings, never changes walking speed, and partly worn ground grows
  back if left alone.
- **Colonies on the web map.** BlueMap now shows every MineColonies colony's borders in
  its team colour, labelled with its name. Click a colony to see its size, buildings and
  citizens. Toggle them under the Colonies layer.


## 0.7.0 - 2026-11-24

- **Crimson Portals no longer come to you.** Crimson Ranger patrols, which spawned near
  players and opened a portal on the spot, are gone. Lesser Crimson Portals now sit in the
  world as fixed, rare sites that stay dormant until someone walks up to one. Only land
  explored after this update gets them. Players with very high warp can still have one open
  near them.
- **Free trade everywhere.** Money and treasuries are switched off for now: any colony trades
  with any colony it can reach, at no cost, nation or not. Being in a nation is cosmetic for
  now (no leases or leader rights). Selling to colonies for coins and the Mechanical Broker
  are off until money comes back.
- **Caravans follow the roads.** Caravans now walk the Minecolonies road signs between
  colonies, and only go where a sign path exists. They ride a tamed, saddled horse from the
  colony's Stable: the trip is as fast as that horse, and its bags and Icy's Better Horses
  cart chest carry extra goods. The crew always comes home, bringing the horse back.
- **Water trade needs docks.** Trading by water needs a dock at each colony (a fisherman's
  hut, or a dock or pier decoration) on one connected body of water. Colonies send their own
  provisioned boats, and players' ships can carry the goods too. Where there's a railway,
  colonies wait for a train instead. Airships and carts no longer create trade routes.
- **World map region tab.** Hovering over a region now shows just its name. Click to pin a
  region tab with labelled ores, plants, trees and mobs, and hover over any icon for its name.
- **Varied continents.** Continents beyond the starting one now vary in size, sit at uneven
  distances, have more irregular coasts and no longer line up on a grid. The starting
  continent is unchanged.
- **Region presets.** Some regions on new continents now roll a themed preset (Great Desert,
  Frozen Wastes, Ghost Orchard... up to the legendary Llama Kingdom), shown on the region
  tab. The starting continent never gets one.


## 0.6.0 - 2026-11-23

- Every region now rolls its own **wild plants** (Farmer's Delight wild crops, pumpkins,
  melons, sweet berries, bamboo, flax, fluffy, Sichuan pepper) and **trees** (spruce, birch,
  BOP fir, maple, palm and more). Want onions? Find a region that has them. Oak grows
  everywhere, and any sapling you plant grows anywhere.
- Regions are much more uniform: each one now sticks to a single family of biomes instead of
  patchworking vanilla and Biomes O' Plenty.
- The region card on the world map no longer names a single biome; it shows the region's
  wild plants and trees instead.
- Only newly explored land changes. Terrain you have already visited stays as it is, and some
  region names may change.


## 0.5.0 - 2026-11-22

- New block: the **Map Table** (cartography table + compass + map, shapeless). It holds a
  shared Xaero's World Map. "Upload my map" adds the area you have explored to the table;
  "Download to my map" fills in only the parts of the table's map you have never explored
  yourself, so your own map is never overwritten. The download is applied when you leave
  the world. Breaking and re-placing the table keeps its map.


## 0.4.0 - 2026-11-22

- Every region now has its own stone. Underground, plain stone is replaced by the stone the
  region rolled: granite, diorite, andesite, tuff, calcite, Create's limestone, scoria,
  scorchia, asurine, crimsite, ochrum or veridium, or Quark's jasper, shale, limestone or
  permafrost. Hot, cold, dry and wet regions favour different stones. `/atlas here` and the
  map's hover card show it. Any of these stones works for stone tools and furnaces.
- Modded ores are now regional too. Each region also gets one or two of zinc, lead, nickel,
  lithium, bort, cinnabar, amber and arcane quartz; the rest do not generate there.
- The ores a region does have are far more common: twice the usual amount, and five times
  where they are abundant.
- Mining near spawn no longer randomly destroys ore. Ore drops still grow the further from
  spawn you mine.
- L_Ender's Cataclysm is back: its bosses, dungeons and gear.
- Stone and ore changes only apply to land generated from now on; ground already explored
  keeps what it has.


## 0.3.0 - 2026-11-22

- **New world.** Every continent is named, separated from the next by open ocean, and split
  into three or four regions. Each region has one kind of country and its own ores and
  mobs: one might have only copper, diamonds and lapis, another iron, gold and emeralds.
  Some ores and mobs are abundant in a region. Large copper and iron veins no longer
  generate. `/atlas here` tells you what the region you stand in holds.
- On Xaero's World Map, continent names show when zoomed out and region names when zoomed
  in. Hover over land to see the region's ores and mobs; abundant ones have a green frame.
- You can found more than one colony. Placing a second Town Hall no longer asks you to
  abandon or delete the first.


## 0.2.5 - 2026-11-22

- Chopped trees now fall over instead of hanging in the air. A felled trunk lies where it
  lands, can be pushed, and hurts a little if it falls on you. Only an axe topples a tree.
- Silent Gear: tools and armour are built from parts you choose, and upgraded with more
  parts rather than thrown away and recrafted.
- Boats, airships and carts can carry trade. Build any vehicle (Create Aeronautics or
  Offroad) with a chest or barrel aboard and stop it near two colonies' Caravan Stations:
  those colonies become linked by ship, cart or airship, and from the next trip on, goods
  sold between them load into the vehicle at one station and unload at the other. Name the
  vehicle with a nameplate and the station tab shows it by name.


## 0.2.4 - 2026-11-22

- Colonies in the same nation trade for free. When a colony needs something, or its
  Caravan Station is below its minimum stock, another colony of the nation sends it at no
  charge: no price and no freight, so the receiving colony needs no money. The caravan still
  packs food for the road and travels as long as any other, but it sets off as soon as the
  goods are ready instead of waiting for the next trade round. If the sending colony's
  station holds none, it fetches them from its own Warehouse first.
- A Caravan Station now looks at everything its colony is waiting on, not only builder
  materials: upgrades, crafters' ingredients, food, fuel, tools, and items a citizen's quest
  asks for. Requests that any of several items can fill (any food, any planks) are filled
  with whatever a seller has. Research is not included: its cost comes from your own
  inventory when you start it.
- The Caravan Station's tab is now **Minimum Stock**, the same list craftsman huts have:
  press Add, search for an item, type how many to keep, and press Done. X removes a line.
  The old export screen is gone.
- New **Trade Stats** tab on the Caravan Station: every item the colony has sent and
  received, spurs earned, spent and net, and caravans departed and received. It counts from
  this update on.


## 0.2.3 - 2026-11-22

- The Caravan Station tab no longer cuts the last digit off an export target: a target
  of 256 showed as "0/25".


## 0.2.2 - 2026-11-22

- The Caravan Station now does its job. Before, it almost never asked Couriers for the
  goods you set it to keep, so nothing reached it and nothing shipped.
- New export screen: press **Manage exports** on the Caravan Station's tab, put an item in
  the slot (your item is not taken), type how many to keep ready, and press Set. The tab
  itself now shows what is kept, what is held, and what is on the road.
- Colonies trade what they need. If your Builder is short of stone bricks and a colony
  you are linked to by road or rail is exporting them, a caravan is sent once your
  colony can pay for the goods and the freight. Small orders are filled too.
- A colony no longer orders the same goods twice while a delivery is still being carried
  into its Warehouse, and no longer re-sells goods it just imported.
- Caravans waiting to leave are shown on the station tab with how much food they still
  need. A station that exports should keep some food (bread, for example) for the road.
- Trade can travel by Create train: a colony with a train station beside its Caravan
  Station can send and receive goods on a shared rail network.


## 0.2.1 - 2026-11-22

- Opening the Caravan Station's tab no longer crashes the game.


## 0.2.0 - 2026-11-22

- New world generation (Continents and Cascades): land comes in large continents separated
  by wide oceans, with reshaped terrain. Only newly generated land is affected.
- Vassalage is replaced by colony membership. A nation now invites colonies directly
  (`/nation invite <nation> <colony>`), or a colony asks to join (`/nation join <colony>
  <nation>`), and the other side answers with `/nation accept`. Inviting a colony no longer
  fails with "no nation with that name". Colonies can leave at any time; a capital has to
  dissolve its nation before joining another. Old vassal links are dropped, so former
  vassal nations start out independent.
- A nation's founder can draw its territory on Xaero's World Map with
  `/nation border draw <nation>`: drag a loop around your colonies and press Enter. It
  shows as a dashed outline around the colonies' own borders, and nations that have not
  drawn one get an automatic outline.
- The Caravan Station now has its own screen. Open the hut to see what it is holding, set
  how much of each good it keeps ready to ship, and watch caravans coming and going with
  the time until they arrive.
- Setting what a station trades no longer needs a command or operator rights: hold an
  item, open the station and press Keep. Anyone with permission to manage the colony's
  buildings can do it.
- Dropped leftover compatibility patches for Apokinetics, which this pack no longer
  includes. They did nothing, and one of them reported a failure on every server start.
- Vanilla villages no longer generate, and wandering traders and zombie villagers are gone.
  Villagers themselves stay, for Create: Thaumaturgy's Arcane Engineers.
- Food prices at a colony now rise when its citizens are going hungry, read from the
  colonists themselves rather than from what the caravan station holds. A well-fed colony
  no longer pays famine prices.
- Courier packages are removed. They could be claimed but never delivered.
- A caravan station no longer makes its own colony import the goods it was set to export.
- The Sculk can now invade a colony that is not part of a nation.
- Messages no longer tell you to run `/settlement` commands that do not exist.
- Fixed a crash on the first start of a new world, when a structure near spawn spawned
  mobs before Mob Champions was ready.


## 0.1.5 - 2026-11-22

- Browsing to the Caravan Station in the build tool no longer crashes the game.
- The Caravan Station is now listed under Infrastructure in whatever building style you
  have selected, so there is no need to switch style packs to find or place one.


## 0.1.4 - 2026-11-21

- A newly found Ancient City can now be woken. Killing things beside one feeds it;
  before this a fresh city ignored everything you did to it.
- The sculk now turns ground at the scale its territory claims, growing outward in
  real sculk fields instead of a few patches around catalysts.


## 0.1.3 - 2026-11-21

- Each Ancient City now has its own pool of points it spends to spread and to send
  invasions. A city nobody bothers earns almost nothing and can never afford a wave.
- Cutting a city's sculk back now feeds it. Clearing a hotspot is a commitment: get in
  and kill the Heart, or leave it angrier than you found it.
- `/sculk pressure` shows each city's balance, its income and what an invasion costs.
- Roads between connected colonies are drawn on the web map, following the signs.


## 0.1.2 - 2026-11-21

- Sculk mobs now hunt animals, so the sculk grows where there is life to kill.
- The pack download no longer carries developer files it never needed.


## 0.1.1 - 2026-11-21

- The sculk no longer claims whole chunks. It spreads from catalysts, growing where
  things die, instead of converting the ground around it on sight.
- Ancient cities are quiet again when you find them. They grow because an empire moves
  in next to them, not because you walked past.
- Sculk territory is drawn in purple on the map.
- Sculk raids now take ground, not just lives.
- Distant Horizons draws a shorter distance, fixing the blocky terrain on the server.


## 0.1.0 - 2026-11-21

- The End has been rebuilt on a new mod, The Beyond, replacing Astrological. **The old End
  was regenerated: anything you built there is gone.**
- Caravans between settlements are now real. NPC porters carry the goods, travel faster and
  safer with a saddle on the shelf, can be robbed on the road, and bring a counter-load home.
- Ancient cities now read as lost from the surface: the ground above one is already sculk.
- Climb walls and ceilings with the Tentacle Rig (Create: Octo Arms).
- Better horses, cameras, cooking, brewing and worldgen decoration: 19 mods added.

## 0.0.1 - 2026-11-21

First public package. Minecraft 1.21.1, NeoForge 21.1.265, 134 mods.

- Popped Purpurite and Cracked Light Jade Tiles are craftable again.
- The white Placard can be dyed again.
- The Alternator and Electric Motor can be automated with a Packager.
- A player may found more than one colony.
