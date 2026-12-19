use std::process::Command;

#[test]
fn cli_returns_only_explicit_policy_decisions() {
    let executable = env!("CARGO_BIN_EXE_scada-policy");
    let permit = Command::new(executable)
        .args(["21", "true", "true", "true", "true"])
        .output()
        .unwrap();
    assert!(permit.status.success());
    assert_eq!(permit.stdout, b"PERMIT\n");

    let reject = Command::new(executable)
        .args(["21", "true", "false", "true", "true"])
        .output()
        .unwrap();
    assert!(reject.status.success());
    assert_eq!(reject.stdout, b"REJECT\n");

    let invalid = Command::new(executable)
        .args(["21", "true", "yes", "true", "true"])
        .output()
        .unwrap();
    assert!(!invalid.status.success());
    assert!(invalid.stdout.is_empty());

    let bad_config = Command::new(executable)
        .env("SCADA_POLICY_REFUSE_TRACED", "invalid")
        .args(["21", "true", "true", "true", "true"])
        .output()
        .unwrap();
    assert!(!bad_config.status.success());
    assert!(bad_config.stdout.is_empty());
}

#[cfg(target_os = "linux")]
#[test]
fn opt_in_check_allows_an_untraced_process() {
    let result = Command::new(env!("CARGO_BIN_EXE_scada-policy"))
        .env("SCADA_POLICY_REFUSE_TRACED", "1")
        .args(["21", "true", "true", "true", "true"])
        .output()
        .unwrap();
    assert!(result.status.success());
    assert_eq!(result.stdout, b"PERMIT\n");
}
