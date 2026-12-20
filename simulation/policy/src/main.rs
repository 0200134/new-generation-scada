use flying_penguin_policy::{authorize_scada, ScadaCommand, ScadaContext, ScadaDecision};
use std::env;
use std::process::ExitCode;

#[cfg(any(target_os = "linux", test))]
fn tracer_pid(status: &str) -> Result<u32, &'static str> {
    let mut fields = status
        .lines()
        .filter_map(|line| line.strip_prefix("TracerPid:"));
    let pid = fields.next().ok_or("TracerPid is missing")?;
    if fields.next().is_some() {
        return Err("duplicate TracerPid");
    }
    pid.trim().parse().map_err(|_| "invalid TracerPid")
}

fn check_debugger() -> Result<(), &'static str> {
    match env::var("SCADA_POLICY_REFUSE_TRACED") {
        Err(env::VarError::NotPresent) => return Ok(()),
        Ok(value) if value == "0" => return Ok(()),
        Ok(value) if value == "1" => {}
        _ => return Err("SCADA_POLICY_REFUSE_TRACED must be 0 or 1"),
    }
    #[cfg(target_os = "linux")]
    {
        let status = std::fs::read_to_string("/proc/self/status")
            .map_err(|_| "cannot read debugger status")?;
        if tracer_pid(&status)? != 0 {
            return Err("debugger detected");
        }
        Ok(())
    }
    #[cfg(not(target_os = "linux"))]
    {
        Err("debugger detection is only available on Linux")
    }
}

fn parse_bool(value: &str) -> Result<bool, &'static str> {
    match value {
        "true" => Ok(true),
        "false" => Ok(false),
        _ => Err("expected true or false"),
    }
}

fn run(args: &[String]) -> Result<ScadaDecision, &'static str> {
    if args.len() != 5 {
        return Err("expected value authorized interlock fresh two_person");
    }
    let value = args[0].parse::<i32>().map_err(|_| "invalid setpoint")?;
    let context = ScadaContext {
        authorized_operator: parse_bool(&args[1])?,
        interlock_ready: parse_bool(&args[2])?,
        command_fresh: parse_bool(&args[3])?,
        two_person_approved: parse_bool(&args[4])?,
        setpoint_min: 0,
        setpoint_max: 100,
    };
    Ok(authorize_scada(ScadaCommand::SetPoint(value), context))
}

fn main() -> ExitCode {
    match check_debugger().and_then(|()| run(&env::args().skip(1).collect::<Vec<_>>())) {
        Ok(ScadaDecision::Permit) => println!("PERMIT"),
        Ok(ScadaDecision::Reject) => println!("REJECT"),
        Ok(ScadaDecision::Quarantine) => println!("QUARANTINE"),
        Err(message) => {
            eprintln!("{message}");
            return ExitCode::FAILURE;
        }
    }
    ExitCode::SUCCESS
}

#[cfg(test)]
mod tests {
    use super::*;

    fn args(items: &[&str]) -> Vec<String> {
        items.iter().map(|item| (*item).to_owned()).collect()
    }

    #[test]
    fn passes_the_full_context_to_the_upstream_policy() {
        assert_eq!(
            run(&args(&["21", "true", "true", "true", "true"])),
            Ok(ScadaDecision::Permit)
        );
        assert_eq!(
            run(&args(&["21", "true", "true", "true", "false"])),
            Ok(ScadaDecision::Reject)
        );
        assert_eq!(
            run(&args(&["101", "true", "true", "true", "true"])),
            Ok(ScadaDecision::Reject)
        );
    }

    #[test]
    fn rejects_invalid_input_instead_of_defaulting() {
        assert!(run(&args(&["21", "yes", "true", "true", "true"])).is_err());
        assert!(run(&args(&["21"])).is_err());
        assert!(run(&args(&["2147483648", "true", "true", "true", "true"])).is_err());
    }

    #[test]
    fn parses_tracer_status_without_silent_defaults() {
        assert_eq!(tracer_pid("Name:\tpolicy\nTracerPid:\t0\n"), Ok(0));
        assert_eq!(tracer_pid("TracerPid:\t123\n"), Ok(123));
        assert!(tracer_pid("Name:\tpolicy\n").is_err());
        assert!(tracer_pid("TracerPid:\tx\n").is_err());
        assert!(tracer_pid("TracerPid:\t0\nTracerPid:\t1\n").is_err());
    }
}
