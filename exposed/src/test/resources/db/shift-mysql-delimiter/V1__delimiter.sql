CREATE TABLE delimited (id INT PRIMARY KEY, note VARCHAR(100) NOT NULL);
CREATE TABLE delimited_log (id INT AUTO_INCREMENT PRIMARY KEY, message VARCHAR(100) NOT NULL);
DELIMITER //
CREATE PROCEDURE add_delimited(IN new_id INT)
BEGIN
    INSERT INTO delimited (id, note) VALUES (new_id, 'a;b // c');
    SELECT new_id;
END//
CREATE FUNCTION twice(value INT) RETURNS INT DETERMINISTIC NO SQL
BEGIN
    RETURN value * 2;
END//
CREATE TRIGGER delimited_audit AFTER INSERT ON delimited FOR EACH ROW
BEGIN
    INSERT INTO delimited_log (message) VALUES (CONCAT('inserted ', NEW.id));
END//
CREATE EVENT delimited_cleanup ON SCHEDULE AT CURRENT_TIMESTAMP + INTERVAL 1 DAY DO
BEGIN
    DELETE FROM delimited_log WHERE id < 0;
END//
DELIMITER ;
CALL add_delimited(1);
INSERT INTO delimited (id, note) VALUES (2, 'two');
