CREATE PROCEDURE add_logged(IN value INT)
BEGIN
    SELECT value;
    SELECT value + 1;
END;
