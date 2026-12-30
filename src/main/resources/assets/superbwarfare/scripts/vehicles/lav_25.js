// Keep the automatic signals and request hazards when both steering keys are held.
function updateVehicleLights(state, defaults) {
    var hazard = state.leftInput && state.rightInput;
    var left = hazard || defaults.turn_l;
    var right = hazard || defaults.turn_r;
    return {
        turn_l: left,
        turn_rear_l: left,
        turn_r: right,
        turn_rear_r: right
    };
}
