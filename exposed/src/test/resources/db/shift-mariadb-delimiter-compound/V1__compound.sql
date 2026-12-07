DELIMITER //
BEGIN NOT ATOMIC
  CREATE TABLE delimiter_compound (id INT PRIMARY KEY);
  INSERT INTO delimiter_compound VALUES (1);
  INSERT INTO delimiter_compound VALUES (2);
END//
DELIMITER ;
