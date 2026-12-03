fn main() -> Result<(), Box<dyn std::error::Error>> {
    println!("cargo:rerun-if-changed=compiler.proto");
    tonic_prost_build::configure()
        .build_client(false)
        .compile_protos(&["compiler.proto"], &["."])?;
    Ok(())
}
