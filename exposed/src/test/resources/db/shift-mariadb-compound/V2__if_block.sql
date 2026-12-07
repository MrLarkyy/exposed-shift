IF (SELECT COUNT(*) FROM compound) = 1 THEN
  CREATE TABLE compound_if (id INT PRIMARY KEY);
  INSERT INTO compound_if VALUES (2);
ELSE
  CREATE TABLE compound_if (id INT PRIMARY KEY);
END IF
