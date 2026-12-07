CREATE TABLE dumped (id INT PRIMARY KEY, note VARCHAR(50));
DELIMITER ;;
/*!50003 CREATE*/ /*!50020 DEFINER=CURRENT_USER*/ /*!50003 PROCEDURE `dump_proc`(IN new_id INT)
BEGIN
    INSERT INTO dumped (id, note) VALUES (new_id, 'x;y');
END */;;
DELIMITER ;
CALL dump_proc(7);
