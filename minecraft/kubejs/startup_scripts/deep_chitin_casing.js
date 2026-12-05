// Deep Chitin casing set (#78): shafts, cogwheels, gearboxes, pipes, chain drives, gearshifts and
// clutches encased in atlas's Reinforced Hull Plate, through Create Encased's own add-on hook.
//
// Why: a submarine's drivetrain sits on the hull's outer surface, and Deep Seas crushes any outer
// block past its depth rating. Create's casings are iron (100 m), so a trench sub could not run a
// shaft to a thruster without it cracking off. Blocks named deep_chitin_* rate as atlas's abyssal
// hull family (300 m, see HullTiers), the same as the hull plate around them.
//
// Encase a shaft, cogwheel or pipe by using a Reinforced Hull Plate on it, like any Create casing.
// The gearbox, chain drive, gearshift and clutch are crafted (kubejs/data/createcasing/recipe).
// Create Encased registers the blocks but ships no models for add-on sets: the blockstates, models
// and textures in kubejs/assets/createcasing are its industrial iron set re-skinned onto hull plate.
CEncasedEvents.registerSets(event => {
    event.createCasing('deep_chitin')
        .existingCasing('atlas:reinforced_hull_plate')
        .ctSprite(() => SpriteShifts.omni('atlas:block/reinforced_hull_plate'))
        .shaft()
        .cogwheel(
            () => SpriteShifts.vertical('createcasing:block/encased_cogwheel/deep_chitin'),
            () => SpriteShifts.horizontal('createcasing:block/encased_cogwheel/deep_chitin'))
        .largeCogwheel()
        .fluidPipe()
        .gearbox()
        .chainDrive()
        .gearshift()
        .clutch()
})
