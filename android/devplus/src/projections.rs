// The shared loader expands 45 dynamic INT8 projections to f32. Use the
// AArch64 FP16 kernels for the large constant-weight projections only.
// Keep attention, normalization, the small classifier heads and CRF in f32.
use tract_onnx::prelude::*;
use tract_onnx::tract_core::{
    floats::FloatPrecisionTranslator, ops::einsum::EinSum, transform::ModelTransform,
};

// The shared upstream loader does not take a precision argument. It builds
// the graph synchronously on the same single worker that owns the runtime.
thread_local! {
    pub static HALF: std::cell::Cell<bool> = const { std::cell::Cell::new(false) };
}

pub fn optimize(model: TypedModel) -> TractResult<TypedModel> {
    if !HALF.get() {
        return model.into_optimized();
    }
    let ids: std::collections::HashSet<_> = model
        .nodes()
        .iter()
        .filter(|node| node.op_is::<EinSum>() && node.name.contains("__f32"))
        .filter(|node| {
            node.inputs.iter().any(|&input| {
                model
                    .outlet_fact(input)
                    .ok()
                    .and_then(|fact| fact.konst.as_ref())
                    .is_some_and(|weights| weights.len() >= 256 * 256)
            })
        })
        .map(|node| node.id)
        .collect();
    // Fail closed if the upstream graph changes. The caller can retry f32.
    if ids.len() != 40 {
        return Err(TractError::msg("unexpected CleanupTagger projection count"));
    }
    let half = FloatPrecisionTranslator::with_filter(DatumType::F32, DatumType::F16, move |node| {
        ids.contains(&node.id)
    })
    .keeping_io(true);
    half.transform_into(model)?.into_optimized()
}
