package body Watchdog_Validation
  with SPARK_Mode
is
   function Report_Is_Valid
     (Reason_Size       : Character_Count;
      Reason_Limit      : Character_Count;
      Terminated_Count  : Process_Count;
      Resurrection_Triggered : Boolean;
      Timestamp_Present : Boolean) return Boolean
   is
      pragma Unreferenced (Terminated_Count, Resurrection_Triggered);
   begin
      return Reason_Size > 0
        and then Reason_Size <= Reason_Limit
        and then Timestamp_Present;
   end Report_Is_Valid;

   function Can_Start_Resurrection (Guard_Active : Boolean) return Boolean is
     (not Guard_Active);

   function Guard_After_Start
     (Guard_Active    : Boolean;
      Spawn_Succeeded : Boolean) return Boolean is
     (Guard_Active or else Spawn_Succeeded);

   function Guard_After_Process_Exit return Boolean is (False);
end Watchdog_Validation;
