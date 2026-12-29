// Keep the automatic signals and request hazards when both steering keys are held.
function updateVehicleLights(state, defaults) {
    var hazard = state.leftInput && state.rightInput;
    return {
        turn_l: hazard || defaults.turn_l,
        turn_r: hazard || defaults.turn_r
    };
}
