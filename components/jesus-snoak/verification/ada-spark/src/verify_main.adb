with Ada.Text_IO; use Ada.Text_IO;
with Snoak_Validation;
with Watchdog_Validation;

procedure Verify_Main
  with SPARK_Mode
is
   procedure Check (Condition : Boolean; Name : String) is
   begin
      if not Condition then
         Put_Line ("FAIL: " & Name);
         raise Program_Error;
      end if;
   end Check;
begin
   Check
     (Snoak_Validation.Result_Is_Valid
        (Succeeded => True,
         Source_Size => 24,
         Source_Limit => 1_000,
         Output_Size => 12,
         Output_Limit => 100,
         Has_Error => False,
         Error_Line => 0),
      "valid Snoak execution");
   Check
     (not Snoak_Validation.Result_Is_Valid
        (Succeeded => True,
         Source_Size => 24,
         Source_Limit => 1_000,
         Output_Size => 101,
         Output_Limit => 100,
         Has_Error => False,
         Error_Line => 0),
      "Snoak output limit");
   Check
     (not Snoak_Validation.Result_Is_Valid
        (Succeeded => True,
         Source_Size => 24,
         Source_Limit => 1_000,
         Output_Size => 12,
         Output_Limit => 100,
         Has_Error => True,
         Error_Line => 1),
      "Snoak success/error consistency");
   Check
     (Snoak_Validation.Result_Is_Valid
        (Succeeded => False,
         Source_Size => 24,
         Source_Limit => 1_000,
         Output_Size => 12,
         Output_Limit => 100,
         Has_Error => True,
         Error_Line => 2),
      "valid Snoak error result");

   Check
     (Watchdog_Validation.Report_Is_Valid
        (Reason_Size => 4,
         Reason_Limit => 100,
         Terminated_Count => 2,
         Resurrection_Triggered => True,
         Timestamp_Present => True),
      "valid watchdog report");
   Check
     (not Watchdog_Validation.Report_Is_Valid
        (Reason_Size => 0,
         Reason_Limit => 100,
         Terminated_Count => 0,
         Resurrection_Triggered => False,
         Timestamp_Present => True),
      "watchdog report requires a reason");
   Check
     (Watchdog_Validation.Can_Start_Resurrection (Guard_Active => False),
      "idle watchdog can start resurrection");
   Check
     (not Watchdog_Validation.Can_Start_Resurrection (Guard_Active => True),
      "active watchdog blocks duplicate resurrection");
   Check
     (Watchdog_Validation.Guard_After_Start
        (Guard_Active => False, Spawn_Succeeded => True),
      "successful spawn holds resurrection guard");
   Check
     (not Watchdog_Validation.Guard_After_Start
        (Guard_Active => False, Spawn_Succeeded => False),
      "failed spawn releases resurrection guard");
   Check
     (not Watchdog_Validation.Guard_After_Process_Exit,
      "process exit releases resurrection guard");

   Put_Line ("Ada/SPARK validation checks passed.");
end Verify_Main;
