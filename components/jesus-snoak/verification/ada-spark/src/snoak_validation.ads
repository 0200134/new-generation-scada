package Snoak_Validation
  with SPARK_Mode
is
   subtype Character_Count is Natural range 0 .. 10_000_000;
   subtype Error_Line_Number is Natural range 0 .. 10_000_000;

   function Result_Is_Valid
     (Succeeded   : Boolean;
      Source_Size : Character_Count;
      Source_Limit : Character_Count;
      Output_Size : Character_Count;
      Output_Limit : Character_Count;
      Has_Error   : Boolean;
      Error_Line  : Error_Line_Number) return Boolean
   with
     Global => null,
     Post =>
       Result_Is_Valid'Result =
         (Source_Size <= Source_Limit
          and then Output_Size <= Output_Limit
          and then
            (if Succeeded
             then not Has_Error and then Error_Line = 0
             else Has_Error));
end Snoak_Validation;
