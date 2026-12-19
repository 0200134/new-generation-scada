package Watchdog_Validation
  with SPARK_Mode
is
   subtype Process_Count is Natural range 0 .. 1_000_000;
   subtype Character_Count is Natural range 0 .. 10_000_000;

   function Report_Is_Valid
     (Reason_Size       : Character_Count;
      Reason_Limit      : Character_Count;
      Terminated_Count  : Process_Count;
      Resurrection_Triggered : Boolean;
      Timestamp_Present : Boolean) return Boolean
   with
     Global => null,
     Post =>
       Report_Is_Valid'Result =
         (Reason_Size > 0
          and then Reason_Size <= Reason_Limit
          and then Timestamp_Present);

   function Can_Start_Resurrection (Guard_Active : Boolean) return Boolean
   with
     Global => null,
     Post => Can_Start_Resurrection'Result = not Guard_Active;

   function Guard_After_Start
     (Guard_Active   : Boolean;
      Spawn_Succeeded : Boolean) return Boolean
   with
     Global => null,
     Post =>
       Guard_After_Start'Result = (Guard_Active or else Spawn_Succeeded);

   function Guard_After_Process_Exit return Boolean
   with
     Global => null,
     Post => not Guard_After_Process_Exit'Result;
end Watchdog_Validation;
