package body Snoak_Validation
  with SPARK_Mode
is
   function Result_Is_Valid
     (Succeeded   : Boolean;
      Source_Size : Character_Count;
      Source_Limit : Character_Count;
      Output_Size : Character_Count;
      Output_Limit : Character_Count;
      Has_Error   : Boolean;
      Error_Line  : Error_Line_Number) return Boolean
   is
   begin
      return Source_Size <= Source_Limit
        and then Output_Size <= Output_Limit
        and then
          (if Succeeded
           then not Has_Error and then Error_Line = 0
           else Has_Error);
   end Result_Is_Valid;
end Snoak_Validation;
