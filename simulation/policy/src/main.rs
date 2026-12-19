use flying_penguin_policy::{authorize_scada, ScadaCommand, ScadaContext, ScadaDecision};
use std::env;
use std::process::ExitCode;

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
    match run(&env::args().skip(1).collect::<Vec<_>>()) {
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
}
