public interface StationDatabase {

    boolean knows(Login login);

    void insert(String station, Reading reading);
}
